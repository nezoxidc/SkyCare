from fastapi.testclient import TestClient

from app.main import app
from app.routers.notifications import notif_store
from app.store import store

client = TestClient(app)


def setup_function() -> None:
    store.reset()
    store.clear_logs()
    notif_store.reset()


def test_health_and_admin_state() -> None:
    res = client.get("/health")
    assert res.status_code == 200
    assert res.json()["status"] == "ok"

    state = client.get("/api/admin/state")
    assert state.status_code == 200
    assert "pms" in state.json()
    assert "transfer" in state.json()


def test_pms_booking_quota_and_cancellation() -> None:
    q = client.get("/api/pms/hotels/HT-01/quota", params={"date": "2026-10-20"})
    assert q.status_code == 200
    assert q.json()["available"] == 5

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

    c = client.delete(f"/api/pms/bookings/{data['booking_ref']}")
    assert c.status_code == 200
    assert c.json()["status"] == "cancelled"
    assert c.json()["remaining_quota"] == 5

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

    client.post(f"/api/transfer/orders/{order['order_id']}/passengers", json={"full_name": "PASS THREE"})
    upg = client.post(f"/api/transfer/orders/{order['order_id']}/passengers", json={"full_name": "PASS FOUR"})
    assert upg.status_code == 200
    assert upg.json()["vehicle_type"] == "minivan"
    assert upg.json()["passengers_count"] == 4

    st = client.patch(f"/api/transfer/orders/{order['order_id']}/status", json={"status": "dispatched"})
    assert st.status_code == 200
    assert st.json()["status"] == "dispatched"


def test_notifications_gateway_and_503_simulation() -> None:
    ok = client.post(
        "/api/notifications/send",
        json={"channel": "sms", "recipient": "+79991112233", "message": "Рейс задержан"},
    )
    assert ok.status_code == 200
    assert ok.json()["status"] == "delivered"

    client.put("/api/notifications/settings", json={"simulate_unavailable": True})
    fail = client.post(
        "/api/notifications/send",
        json={"channel": "push", "recipient": "user-1", "message": "Тест"},
    )
    assert fail.status_code == 503
    assert fail.json()["error"]["code"] == "SMS_GATEWAY_UNAVAILABLE"

    logs = client.get("/api/logs", params={"system": "notifications"}).json()
    assert any(entry["status_code"] == 503 for entry in logs)


def test_dcs_push_flights_requires_airline_token() -> None:
    res = client.post("/api/dcs/push/flights", json={})
    assert res.status_code == 403
    assert res.json()["error"]["code"] == "AIRLINE_STAFF_REQUIRED"


def test_ui_and_swagger_served() -> None:
    index = client.get("/")
    assert index.status_code == 200
    assert "Поставщик данных DCS" in index.text
    assert "Шлюз SMS / push" in index.text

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
