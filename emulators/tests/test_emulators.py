from fastapi.testclient import TestClient

from app.main import app
from app.store import store

client = TestClient(app)


def setup_function() -> None:
    store.reset()
    store.clear_logs()


def test_health_and_admin_state() -> None:
    res = client.get("/health")
    assert res.status_code == 200
    assert res.json()["status"] == "ok"

    state = client.get("/api/admin/state")
    assert state.status_code == 200
    assert len(state.json()["board"]["flights"]) == 4


def test_board_lookup_and_delay_update() -> None:
    # Lookup by flight number with dash (SU-123 -> SU123)
    res = client.get("/api/board/flights/SU-123")
    assert res.status_code == 200
    body = res.json()
    assert body["flight_number"] == "SU123"
    assert body["delay_minutes"] == 300
    assert body["status"] == "delayed"
    assert body["delay_reason"]

    # Update delay by hours
    upd = client.patch(
        "/api/board/flights/FL-1002/delay",
        json={"delay_hours": 5, "reason_code": "WEATHER", "reason_text": "Снегопад в Пулково"},
    )
    assert upd.status_code == 200
    assert upd.json()["delay_minutes"] == 300
    assert upd.json()["delay_reason"] == "Снегопад в Пулково"

    # Reset back to scheduled
    rst = client.post("/api/board/flights/FL-1002/reset")
    assert rst.status_code == 200
    assert rst.json()["status"] == "scheduled"
    assert rst.json()["delay_minutes"] == 0


def test_pms_booking_quota_and_cancellation() -> None:
    # Initial quota for HT-01 on 2026-10-20 is 5
    q = client.get("/api/pms/hotels/HT-01/quota", params={"date": "2026-10-20"})
    assert q.status_code == 200
    assert q.json()["available"] == 5

    # Book a room
    b = client.post(
        "/api/pms/bookings",
        json={
            "hotel_id": "HT-01",
            "date": "2026-10-20",
            "passenger_name": "IVANOV IVAN",
            "pnr": "ABC1234",
            "flight_number": "SU1234",
            "case_id": "CASE-0001",
        },
    )
    assert b.status_code == 200
    data = b.json()
    assert data["message"] == "Запрос принят, номер из квоты забронирован"
    assert data["remaining_quota"] == 4

    # Cancel returns room to quota
    c = client.delete(f"/api/pms/bookings/{data['booking_ref']}")
    assert c.status_code == 200
    assert c.json()["status"] == "cancelled"
    assert c.json()["remaining_quota"] == 5

    # Force no quota simulation
    client.put("/api/pms/settings", json={"force_no_quota": True, "simulate_unavailable": False})
    fail = client.post(
        "/api/pms/bookings",
        json={
            "date": "2026-10-20",
            "passenger_name": "PETROV PETR",
            "flight_number": "SU1234",
        },
    )
    assert fail.status_code == 409
    assert fail.json()["error"]["code"] == "NO_QUOTA"


def test_transfer_dispatch_auto_vehicle_and_upgrade() -> None:
    # 2 passengers -> taxi
    res = client.post(
        "/api/transfer/dispatch",
        json={
            "flight_number": "SU1234",
            "passengers": [
                {"full_name": "IVANOV IVAN", "pnr": "ABC1234", "seat": "12A"},
                {"full_name": "PETROVA ANNA", "pnr": "DEF5678", "seat": "14C"},
            ],
        },
    )
    assert res.status_code == 200
    order = res.json()
    assert order["vehicle_type"] == "taxi"
    assert order["passengers_count"] == 2

    # Add 2 more passengers -> automatically upgrades to minivan (4 passengers)
    client.post(f"/api/transfer/orders/{order['order_id']}/passengers", json={"full_name": "PASS THREE"})
    upg = client.post(f"/api/transfer/orders/{order['order_id']}/passengers", json={"full_name": "PASS FOUR"})
    assert upg.status_code == 200
    assert upg.json()["vehicle_type"] == "minivan"
    assert upg.json()["passengers_count"] == 4

    # Status transition
    st = client.patch(f"/api/transfer/orders/{order['order_id']}/status", json={"status": "dispatched"})
    assert st.status_code == 200
    assert st.json()["status"] == "dispatched"


def test_request_logging_and_503_simulation() -> None:
    client.put("/api/board/settings", json={"simulate_unavailable": True})
    res = client.get("/api/board/flights/SU123")
    assert res.status_code == 503
    assert res.json()["error"]["code"] == "BOARD_UNAVAILABLE"

    logs = client.get("/api/logs", params={"system": "board"}).json()
    assert any(entry["status_code"] == 503 and entry["path"] == "/api/board/flights/SU123" for entry in logs)


def test_ui_and_swagger_served() -> None:
    index = client.get("/")
    assert index.status_code == 200
    assert "Эмулятор онлайн-табло аэропорта" in index.text

    assert client.get("/static/app.js").status_code == 200
    assert client.get("/static/demo-tester.js").status_code == 200
    assert client.get("/static/dcs-tab.js").status_code == 200
    assert client.get("/static/styles.css").status_code == 200
    assert client.get("/docs").status_code == 200


def test_dcs_status_and_generator_logic(tmp_path) -> None:
    st = client.get("/api/dcs/status")
    assert st.status_code == 200
    body = st.json()
    assert "running" in body
    assert "dataset" in body

    from scripts.generate_s7_dataset import generate_all
    meta = generate_all(
        out_dir=tmp_path,
        passengers_count=50,
        flights_per_day=3,
        days=2,
        checkins_days=1,
        pax_per_flight=10,
        seed=7,
    )
    assert meta["passengers_count"] == 50
    assert meta["flights_count"] == 6
    assert meta["check_ins_count"] == 30
    assert (tmp_path / "passengers.json").exists()
    assert (tmp_path / "flights.json").exists()
    assert (tmp_path / "check_ins.json").exists()
    assert (tmp_path / "seed_postgres.sql").exists()


