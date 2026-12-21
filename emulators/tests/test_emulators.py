from fastapi.testclient import TestClient

from app.main import app
from app.routers.baggage import baggage_store
from app.routers.hotels import hotel_store
from app.routers.notifications import notif_store
from app.routers.transfers import transfer_store
from app.store import store

client = TestClient(app)


def setup_function() -> None:
    store.reset()
    notif_store.reset()
    hotel_store.reset()
    transfer_store.reset()
    baggage_store.reset()


def test_health_admin_state_and_reset() -> None:
    res = client.get("/health")
    assert res.status_code == 200
    body = res.json()
    assert body["status"] == "ok"
    assert "dcs" in body["emulators"]
    assert "hotels" in body["emulators"]
    assert "transfers" in body["emulators"]
    assert "baggage" in body["emulators"]
    assert "notifications" in body["emulators"]
    assert body["emulators"]["hotels"]["available"] is True
    assert body["emulators"]["transfers"]["available"] is True
    assert body["emulators"]["baggage"]["available"] is True
    assert "pms" not in body["emulators"]
    assert "transfer" not in body["emulators"]

    state = client.get("/api/admin/state")
    assert state.status_code == 200
    state_body = state.json()
    assert "logs" in state_body
    assert "hotels" in state_body
    assert "transfers" in state_body
    assert "baggage" in state_body

    # Mutate all partner stores and verify /api/reset restores defaults
    client.put("/api/hotels/settings", json={"simulate_unavailable": True})
    client.put("/api/transfers/settings", json={"simulate_unavailable": True})
    client.put("/api/baggage/settings", json={"simulate_unavailable": True})
    client.post("/api/hotels", json={"name": "Temp Hotel", "airport_iata": "LED", "total_rooms": 5})

    reset_res = client.post("/api/reset")
    assert reset_res.status_code == 200
    assert reset_res.json()["status"] == "reset"

    hotels_after = client.get("/api/hotels").json()
    assert hotels_after["simulate_unavailable"] is False
    assert len(hotels_after["hotels"]) == 3
    assert client.get("/api/transfers").json()["simulate_unavailable"] is False
    assert client.get("/api/baggage/cells").json()["simulate_unavailable"] is False


def test_removed_legacy_providers_return_404() -> None:
    assert client.get("/api/pms/hotels").status_code == 404
    assert client.get("/api/transfer/orders").status_code == 404
    assert client.get("/api/board/flights").status_code == 404


def test_hotels_crud_booking_exhaustion_cancel_and_503() -> None:
    initial = client.get("/api/hotels")
    assert initial.status_code == 200
    body = initial.json()
    assert body["simulate_unavailable"] is False
    assert len(body["hotels"]) == 3
    assert body["bookings"] == []

    led_only = client.get("/api/hotels", params={"airport_iata": "led"}).json()
    assert len(led_only["hotels"]) == 1
    assert led_only["hotels"][0]["id"] == "HT-01"
    assert led_only["hotels"][0]["free_rooms"] == 40

    # Create synthetic hotel
    created = client.post(
        "/api/hotels",
        json={"name": "Тест Плаза", "airport_iata": "LED", "total_rooms": 1},
    )
    assert created.status_code == 200
    new_hotel = created.json()
    assert new_hotel["name"] == "Тест Плаза"
    assert new_hotel["airport_iata"] == "LED"
    assert new_hotel["total_rooms"] == 1
    assert new_hotel["free_rooms"] == 1
    assert new_hotel["active"] is True

    # Patch hotel
    patched = client.patch(
        f"/api/hotels/{new_hotel['id']}",
        json={"total_rooms": 1, "contact_phone": "+7 (812) 999-00-00"},
    )
    assert patched.status_code == 200
    assert patched.json()["contact_phone"] == "+7 (812) 999-00-00"
    assert client.patch("/api/hotels/HT-999", json={"active": False}).status_code == 404

    # Book specific hotel with 1 room -> succeeds, second booking -> 409 NO_ROOMS_AVAILABLE
    bk1 = client.post(
        "/api/hotels/bookings",
        json={
            "hotel_id": new_hotel["id"],
            "passenger_name": "IVANOV IVAN",
            "flight_number": "S71042",
            "pnr": "ABC123",
            "check_in": "2026-12-15",
            "check_out": "2026-12-16",
        },
    )
    assert bk1.status_code == 200
    bk1_body = bk1.json()
    assert bk1_body["booking_id"].startswith("BRN-")
    assert bk1_body["hotel_id"] == new_hotel["id"]
    assert bk1_body["hotel_name"] == "Тест Плаза"
    assert bk1_body["status"] == "booked"

    bk2 = client.post(
        "/api/hotels/bookings",
        json={"hotel_id": new_hotel["id"], "passenger_name": "PETROV PETR"},
    )
    assert bk2.status_code == 409
    assert bk2.json()["error"]["code"] == "NO_ROOMS_AVAILABLE"

    # Cancel frees room -> booking succeeds again
    cancel = client.post(f"/api/hotels/bookings/{bk1_body['booking_id']}/cancel")
    assert cancel.status_code == 200
    assert cancel.json()["status"] == "cancelled"

    bk3 = client.post(
        "/api/hotels/bookings",
        json={"hotel_id": new_hotel["id"], "passenger_name": "PETROV PETR"},
    )
    assert bk3.status_code == 200

    # Unconfigured S7 spoke falls back to first active hotel with free rooms
    bk_spoke = client.post(
        "/api/hotels/bookings",
        json={"airport_iata": "AER", "passenger_name": "SIDOROV SERGEY"},
    )
    assert bk_spoke.status_code == 200
    assert bk_spoke.json()["hotel_id"] == "HT-01"

    # Simulate 503 outage
    client.put("/api/hotels/settings", json={"simulate_unavailable": True})
    outage = client.post(
        "/api/hotels/bookings",
        json={"airport_iata": "LED", "passenger_name": "SMIRNOV SERGEY"},
    )
    assert outage.status_code == 503
    assert outage.json()["error"]["code"] == "HOTEL_API_UNAVAILABLE"

    logs = client.get("/api/logs", params={"system": "hotels"}).json()
    assert any(entry["status_code"] == 503 for entry in logs)
    assert any(entry["status_code"] == 409 for entry in logs)


def test_transfers_crud_assignment_exhaustion_cancel_and_503() -> None:
    initial = client.get("/api/transfers")
    assert initial.status_code == 200
    body = initial.json()
    assert body["simulate_unavailable"] is False
    assert len(body["transfers"]) == 4

    filtered = client.get("/api/transfers", params={"airport_iata": "LED", "direction": "to_airport"}).json()
    assert len(filtered["transfers"]) == 1
    assert filtered["transfers"][0]["id"] == "TR-02"

    # Create synthetic shuttle
    created = client.post(
        "/api/transfers",
        json={"vehicle_number": "Т999ТТ78", "airport_iata": "LED", "capacity": 12},
    )
    assert created.status_code == 200
    new_tr = created.json()
    assert new_tr["vehicle_number"] == "Т999ТТ78"
    assert new_tr["capacity"] == 12
    assert new_tr["free_seats"] == 12
    assert new_tr["direction"] == "to_hotel"

    # Patch capacity to 1 and status to boarding
    patched = client.patch(
        f"/api/transfers/{new_tr['id']}",
        json={"capacity": 1, "status": "boarding", "departure_time": "02:15"},
    )
    assert patched.status_code == 200
    assert patched.json()["capacity"] == 1
    assert patched.json()["status"] == "boarding"
    assert patched.json()["departure_time"] == "02:15"
    assert client.patch("/api/transfers/TR-999", json={"capacity": 5}).status_code == 404

    # Assign 1 passenger -> succeeds, 2nd -> 409 NO_SEATS_AVAILABLE
    as1 = client.post(
        "/api/transfers/assignments",
        json={
            "transfer_id": new_tr["id"],
            "passenger_name": "IVANOV IVAN",
            "flight_number": "S71042",
            "pnr": "ABC123",
        },
    )
    assert as1.status_code == 200
    as1_body = as1.json()
    assert as1_body["assignment_id"].startswith("TRN-")
    assert as1_body["transfer_id"] == new_tr["id"]
    assert as1_body["vehicle_number"] == "Т999ТТ78"
    assert as1_body["status"] == "assigned"

    as2 = client.post(
        "/api/transfers/assignments",
        json={"transfer_id": new_tr["id"], "passenger_name": "PETROV PETR"},
    )
    assert as2.status_code == 409
    assert as2.json()["error"]["code"] == "NO_SEATS_AVAILABLE"

    # Cancel frees seat
    cancel = client.post(f"/api/transfers/assignments/{as1_body['assignment_id']}/cancel")
    assert cancel.status_code == 200
    assert cancel.json()["status"] == "cancelled"

    # Departed shuttle rejects new assignments
    client.patch(f"/api/transfers/{new_tr['id']}", json={"status": "departed"})
    as_dep = client.post(
        "/api/transfers/assignments",
        json={"transfer_id": new_tr["id"], "passenger_name": "PETROV PETR"},
    )
    assert as_dep.status_code == 409
    assert as_dep.json()["error"]["code"] == "NO_SEATS_AVAILABLE"

    # Auto-pick by airport_iata + direction
    as_auto = client.post(
        "/api/transfers/assignments",
        json={"airport_iata": "DME", "direction": "to_hotel", "passenger_name": "SIDOROV SERGEY"},
    )
    assert as_auto.status_code == 200
    assert as_auto.json()["transfer_id"] == "TR-03"

    # Simulate 503 outage
    client.put("/api/transfers/settings", json={"simulate_unavailable": True})
    outage = client.post(
        "/api/transfers/assignments",
        json={"airport_iata": "LED", "direction": "to_hotel", "passenger_name": "SMIRNOV SERGEY"},
    )
    assert outage.status_code == 503
    assert outage.json()["error"]["code"] == "TRANSFER_API_UNAVAILABLE"

    logs = client.get("/api/logs", params={"system": "transfers"}).json()
    assert any(entry["status_code"] == 503 for entry in logs)


def test_baggage_crud_store_exhaustion_release_and_503() -> None:
    initial = client.get("/api/baggage/cells")
    assert initial.status_code == 200
    body = initial.json()
    assert body["simulate_unavailable"] is False
    assert len(body["cells"]) == 6

    ovb_cells = client.get("/api/baggage/cells", params={"airport_iata": "OVB"}).json()
    assert len(ovb_cells["cells"]) == 1
    assert ovb_cells["cells"][0]["id"] == "CELL-06"

    # Create synthetic cell
    created = client.post(
        "/api/baggage/cells",
        json={"cell_number": "Z-99", "airport_iata": "LED", "max_weight_kg": 45},
    )
    assert created.status_code == 200
    new_cell = created.json()
    assert new_cell["cell_number"] == "Z-99"
    assert new_cell["max_weight_kg"] == 45.0
    assert new_cell["status"] == "available"

    # Patch cell to maintenance and back
    maint = client.patch(f"/api/baggage/cells/{new_cell['id']}", json={"status": "maintenance"})
    assert maint.status_code == 200
    assert maint.json()["status"] == "maintenance"

    # Attempting to store explicitly in maintenance cell -> 409
    fail_maint = client.post(
        "/api/baggage/store",
        json={"cell_id": new_cell["id"], "passenger_name": "IVANOV IVAN", "weight_kg": 20.0},
    )
    assert fail_maint.status_code == 409
    assert fail_maint.json()["error"]["code"] == "NO_CELLS_AVAILABLE"

    # Re-enable cell
    client.patch(f"/api/baggage/cells/{new_cell['id']}", json={"status": "available"})
    assert client.patch("/api/baggage/cells/CELL-999", json={"status": "maintenance"}).status_code == 404

    # Heavy bag (42 kg) in LED selects Z-99 (45 kg) because A-01..A-03 are <= 35 kg
    st1 = client.post(
        "/api/baggage/store",
        json={
            "airport_iata": "LED",
            "passenger_name": "IVANOV IVAN",
            "flight_number": "S71042",
            "pnr": "ABC123",
            "weight_kg": 42.0,
            "baggage_type": "oversize",
        },
    )
    assert st1.status_code == 200
    st1_body = st1.json()
    assert st1_body["storage_id"].startswith("LCK-")
    assert st1_body["cell_id"] == new_cell["id"]
    assert st1_body["cell_number"] == "Z-99"
    assert st1_body["status"] == "stored"
    assert st1_body["baggage_tag"]

    # Trying to put occupied cell into maintenance -> 409 CELL_OCCUPIED
    occ_patch = client.patch(f"/api/baggage/cells/{new_cell['id']}", json={"status": "maintenance"})
    assert occ_patch.status_code == 409
    assert occ_patch.json()["error"]["code"] == "CELL_OCCUPIED"

    # Second 42 kg bag in LED -> 409 NO_CELLS_AVAILABLE
    st2 = client.post(
        "/api/baggage/store",
        json={"airport_iata": "LED", "passenger_name": "PETROV PETR", "weight_kg": 42.0},
    )
    assert st2.status_code == 409
    assert st2.json()["error"]["code"] == "NO_CELLS_AVAILABLE"

    # Release frees cell back to available
    rel = client.post(f"/api/baggage/store/{st1_body['storage_id']}/release")
    assert rel.status_code == 200
    assert rel.json()["status"] == "returned"

    cells_after = client.get("/api/baggage/cells", params={"airport_iata": "LED"}).json()["cells"]
    z99 = next(c for c in cells_after if c["id"] == new_cell["id"])
    assert z99["status"] == "available"
    assert z99["occupant_name"] is None
    assert z99["baggage_tag"] is None

    # Simulate 503 outage
    client.put("/api/baggage/settings", json={"simulate_unavailable": True})
    outage = client.post(
        "/api/baggage/store",
        json={"airport_iata": "LED", "passenger_name": "SMIRNOV SERGEY", "weight_kg": 15.0},
    )
    assert outage.status_code == 503
    assert outage.json()["error"]["code"] == "BAGGAGE_API_UNAVAILABLE"

    logs = client.get("/api/logs", params={"system": "baggage"}).json()
    assert any(entry["status_code"] == 503 for entry in logs)


def test_notifications_gateway_and_503_simulation() -> None:
    ok = client.post(
        "/api/notifications/send",
        json={
            "channel": "sms",
            "recipient": "+79991112233",
            "message": "Рейс задержан",
            "flight_number": "S71042",
            "case_id": "CASE-0001",
        },
    )
    assert ok.status_code == 200
    body = ok.json()
    assert body["status"] == "delivered"
    assert body["flight_number"] == "S71042"
    assert body["case_id"] == "CASE-0001"

    client.put("/api/notifications/settings", json={"simulate_unavailable": True})
    fail = client.post(
        "/api/notifications/send",
        json={"channel": "push", "recipient": "user-1", "message": "Тест"},
    )
    assert fail.status_code == 503
    assert fail.json()["error"]["code"] == "SMS_GATEWAY_UNAVAILABLE"

    logs = client.get("/api/logs", params={"system": "notifications"}).json()
    assert any(entry["status_code"] == 503 for entry in logs)


def test_dcs_push_flights_uses_api_key(tmp_path, monkeypatch) -> None:
    import json
    import httpx
    from app.routers import dcs as dcs_router

    monkeypatch.setattr(dcs_router, "GEN_DIR", tmp_path)

    # 1. Missing dataset returns 404 DATASET_NOT_GENERATED
    missing = client.post("/api/dcs/push/flights", json={})
    assert missing.status_code == 404
    assert missing.json()["error"]["code"] == "DATASET_NOT_GENERATED"

    # 2. With flights.json present, pushes to /api/v1/flights/import using X-Api-Key (no airline_token)
    sample_flights = [
        {
            "carrier": "S7",
            "flight_number": "S71001",
            "flight_date": "2026-12-20",
            "origin": "DME",
            "destination": "OVB",
            "scheduled_departure": "2026-12-20T12:00:00",
        },
        {
            "carrier": "S7",
            "flight_number": "S71002",
            "flight_date": "2026-12-20",
            "origin": "LED",
            "destination": "DME",
            "scheduled_departure": "2026-12-20T14:00:00",
        },
    ]
    (tmp_path / "flights.json").write_text(json.dumps(sample_flights), encoding="utf-8")

    captured: list[dict] = []

    class FakeResponse:
        status_code = 200
        text = '{"imported_count": 2}'

        def json(self):
            return {"imported_count": 2}

    async def fake_post(self, url, json=None, headers=None, **kwargs):
        captured.append({"url": url, "json": json, "headers": headers})
        return FakeResponse()

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)

    res = client.post("/api/dcs/push/flights", json={"target_url": "http://backend:8080", "limit": 10})
    assert res.status_code == 200
    body = res.json()
    assert body["status"] == "imported"
    assert body["flights_sent"] == 2
    assert len(captured) == 1
    assert captured[0]["url"] == "http://backend:8080/api/v1/flights/import"
    assert captured[0]["headers"]["X-Api-Key"] == dcs_router.DEFAULT_API_KEY
    assert "Authorization" not in captured[0]["headers"]
    assert len(captured[0]["json"]["flights"]) == 2


def test_ui_and_swagger_protected() -> None:
    index = client.get("/")
    assert index.status_code == 200
    assert "SkyCare" in index.text
    assert "DCS" in index.text
    assert "SMS / Push шлюз" in index.text

    assert client.get("/static/app.js").status_code == 200
    assert client.get("/static/dcs-tab.js").status_code == 200
    assert client.get("/static/styles.css").status_code == 200

    # Swagger UI, ReDoc и OpenAPI JSON требуют Basic Auth
    for path in ("/docs", "/redoc", "/openapi.json"):
        unauth = client.get(path)
        assert unauth.status_code == 401
        assert "Basic" in unauth.headers.get("www-authenticate", "")

    assert client.get("/docs", auth=("swagger", "wrong")).status_code == 401

    ok_docs = client.get("/docs", auth=("swagger", "skycare-docs-dev"))
    assert ok_docs.status_code == 200
    assert "noindex" in ok_docs.headers.get("x-robots-tag", "")
    openapi = client.get("/openapi.json", auth=("swagger", "skycare-docs-dev"))
    assert openapi.status_code == 200
    paths = openapi.json()["paths"]
    assert "/api/hotels" in paths
    assert "/api/hotels/bookings" in paths
    assert "/api/transfers" in paths
    assert "/api/transfers/assignments" in paths
    assert "/api/baggage/cells" in paths
    assert "/api/baggage/store" in paths


def test_dcs_status_and_generator_logic(tmp_path) -> None:
    st = client.get("/api/dcs/status")
    assert st.status_code == 200
    body = st.json()
    assert "running" in body
    assert "dataset" in body

    from datetime import datetime, timedelta
    from app.time_utils import now_msk_naive
    from scripts.generate_s7_dataset import generate_all

    before_msk = now_msk_naive()
    meta = generate_all(
        out_dir=tmp_path,
        passengers_count=50,
        flights_per_day=24,
        days=2,
        pax_per_flight=5,
        seed=7,
        checkins_window_hours=12,
    )
    after_msk = now_msk_naive()
    assert meta["passengers_count"] == 50
    assert meta["flights_count"] == 48
    assert meta["check_ins_count"] > 0
    assert meta["check_ins_window_hours"] == 12
    assert meta["timezone"] == "Europe/Moscow"
    assert meta["generated_at"].endswith("+03:00")
    assert (tmp_path / "passengers.json").exists()
    assert (tmp_path / "flights.json").exists()
    assert (tmp_path / "check_ins.json").exists()
    assert not (tmp_path / "seed_postgres.sql").exists()

    import json

    raw_flights = json.loads((tmp_path / "flights.json").read_text(encoding="utf-8"))
    flights_by_key = {
        (f["flight_number"], f["flight_date"]): datetime.fromisoformat(f["scheduled_departure"])
        for f in raw_flights
    }
    for f in raw_flights:
        assert "Z" not in f["scheduled_departure"]
        assert "+" not in f["scheduled_departure"]

    check_ins = json.loads((tmp_path / "check_ins.json").read_text(encoding="utf-8"))
    assert len(check_ins) == meta["check_ins_count"]
    for item in check_ins:
        dep = flights_by_key[(item["flight_number"], item["flight_date"])]
        assert before_msk < dep <= after_msk + timedelta(hours=12, minutes=1)
        assert "Z" not in item["scheduled_departure"]
        assert "+" not in item["scheduled_departure"]
        assert "Z" not in item["checked_in_at"]
        assert "+" not in item["checked_in_at"]

    first = check_ins[0]
    assert "flight" not in first
    assert first["event_id"].startswith("S7-EVT-")
    assert first["flight_number"].startswith("S7")
    assert first["flight_date"]
    assert first["pnr"]
    assert first["seat"]
    assert first["full_name"] == first["passenger"]["full_name"]
    assert first["phone"] == first["passenger"]["phone"]
    assert first["phone"].startswith("+")
    assert "TEL:+" in first["barcode"]
    assert first["phone"] in first["barcode"]
    assert "seed_sql" not in meta["files"]


def test_time_utils_moscow_timezone() -> None:
    from datetime import datetime, timedelta, timezone
    from app.time_utils import MOSCOW_TZ, now_msk, now_msk_naive, parse_msk_naive

    aware = now_msk()
    assert aware.tzinfo is not None
    assert aware.utcoffset() == timedelta(hours=3)
    assert MOSCOW_TZ.utcoffset(aware) == timedelta(hours=3)

    naive = now_msk_naive()
    assert naive.tzinfo is None
    utc_now = datetime.now(timezone.utc).replace(tzinfo=None, microsecond=0)
    delta_sec = abs((naive - (utc_now + timedelta(hours=3))).total_seconds())
    assert delta_sec < 5

    assert parse_msk_naive("2026-12-21T15:30:00") == datetime(2026, 12, 21, 15, 30, 0)
    assert parse_msk_naive("2026-12-21T12:30:00Z") == datetime(2026, 12, 21, 15, 30, 0)
    assert parse_msk_naive("2026-12-21T15:30:00+03:00") == datetime(2026, 12, 21, 15, 30, 0)


def test_dcs_moscow_window_and_queue_prioritization(tmp_path, monkeypatch) -> None:
    import json
    import random
    from datetime import date, datetime, timedelta
    import httpx
    from app.routers import dcs as dcs_router
    from scripts.generate_s7_dataset import generate_check_ins, generate_flights, generate_passengers

    fixed_now_msk = datetime(2026, 12, 21, 15, 0, 0)
    rng = random.Random(123)
    passengers = generate_passengers(40, rng)
    flights = generate_flights(date(2026, 12, 21), days=2, per_day=24, rng=rng)
    check_ins = generate_check_ins(
        passengers,
        flights,
        checkins_window_hours=12,
        pax_per_flight=2,
        rng=rng,
        run_tag="0123",
        now_msk_dt=fixed_now_msk,
    )
    assert check_ins
    for item in check_ins:
        dep = datetime.fromisoformat(item["scheduled_departure"])
        # Must be strictly future in MSK (>= +15m, <= +12h), never UTC-shifted past flights (12:15..14:59)
        assert fixed_now_msk + timedelta(minutes=15) <= dep <= fixed_now_msk + timedelta(hours=12)

    # Verify DcsStreamState filters departed MSK flights and prioritizes the 12h MSK window
    monkeypatch.setattr(dcs_router, "GEN_DIR", tmp_path)
    monkeypatch.setattr(dcs_router, "now_msk_naive", lambda: fixed_now_msk)

    sample_checkins = [
        {
            "event_id": "EVT-PAST",
            "flight_number": "S71010",
            "flight_date": "2026-12-21",
            "scheduled_departure": "2026-12-21T14:30:00",
            "sequence_number": "0001",
            "passenger": {"external_id": "PAX-1"},
        },
        {
            "event_id": "EVT-NOW",
            "flight_number": "S71011",
            "flight_date": "2026-12-21",
            "scheduled_departure": "2026-12-21T15:00:00",
            "sequence_number": "0002",
            "passenger": {"external_id": "PAX-2"},
        },
        {
            "event_id": "EVT-LATER-18H",
            "flight_number": "S71020",
            "flight_date": "2026-12-22",
            "scheduled_departure": "2026-12-22T09:00:00",
            "sequence_number": "0003",
            "passenger": {"external_id": "PAX-3"},
        },
        {
            "event_id": "EVT-WIN-6H",
            "flight_number": "S71015",
            "flight_date": "2026-12-21",
            "scheduled_departure": "2026-12-21T21:00:00",
            "sequence_number": "0004",
            "passenger": {"external_id": "PAX-4"},
        },
        {
            "event_id": "EVT-WIN-1H",
            "flight_number": "S71012",
            "flight_date": "2026-12-21",
            "scheduled_departure": "2026-12-21T16:00:00",
            "sequence_number": "0005",
            "passenger": {"external_id": "PAX-5"},
        },
    ]
    (tmp_path / "check_ins.json").write_text(json.dumps(sample_checkins), encoding="utf-8")

    state_strict = dcs_router.DcsStreamState()
    strict_items = state_strict.next_unique_items(10, order_mode="strict_nearest", unique_only=True)
    assert [it["event_id"] for it in strict_items] == ["EVT-WIN-1H", "EVT-WIN-6H", "EVT-LATER-18H"]

    state_nearest = dcs_router.DcsStreamState()
    nearest_items = state_nearest.next_unique_items(10, order_mode="nearest_first", unique_only=True)
    nearest_ids = [it["event_id"] for it in nearest_items]
    assert "EVT-PAST" not in nearest_ids
    assert "EVT-NOW" not in nearest_ids
    assert set(nearest_ids[:2]) == {"EVT-WIN-1H", "EVT-WIN-6H"}
    assert nearest_ids[2] == "EVT-LATER-18H"

    # Verify push/flights skips departed MSK flights when upcoming flights exist
    sample_flights = [
        {
            "carrier": "S7",
            "flight_number": "S71001",
            "flight_date": "2026-12-21",
            "origin": "DME",
            "destination": "OVB",
            "scheduled_departure": "2026-12-21T13:00:00",
        },
        {
            "carrier": "S7",
            "flight_number": "S71002",
            "flight_date": "2026-12-21",
            "origin": "DME",
            "destination": "LED",
            "scheduled_departure": "2026-12-21T16:30:00",
        },
    ]
    (tmp_path / "flights.json").write_text(json.dumps(sample_flights), encoding="utf-8")

    captured: list[dict] = []

    class FakeResp:
        status_code = 200
        text = '{"imported_count": 1}'

        def json(self):
            return {"imported_count": 1}

    async def fake_post(self, url, json=None, headers=None, **kwargs):
        captured.append({"url": url, "json": json})
        return FakeResp()

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    push_res = client.post("/api/dcs/push/flights", json={"target_url": "http://backend:8080", "limit": 10})
    assert push_res.status_code == 200
    assert len(captured) == 1
    assert [f["flight_number"] for f in captured[0]["json"]["flights"]] == ["S71002"]


def test_swagger_can_be_disabled(monkeypatch) -> None:
    monkeypatch.setenv("SWAGGER_ENABLED", "false")
    for path in ("/docs", "/redoc", "/openapi.json"):
        res = client.get(path, auth=("swagger", "skycare-docs-dev"))
        assert res.status_code == 404
