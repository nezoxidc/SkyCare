from fastapi.testclient import TestClient

from app.main import app
from app.routers.notifications import notif_store
from app.store import store

client = TestClient(app)


def setup_function() -> None:
    store.reset()
    notif_store.reset()


def test_health_and_admin_state() -> None:
    res = client.get("/health")
    assert res.status_code == 200
    body = res.json()
    assert body["status"] == "ok"
    assert "dcs" in body["emulators"]
    assert "notifications" in body["emulators"]
    assert "pms" not in body["emulators"]
    assert "transfer" not in body["emulators"]

    state = client.get("/api/admin/state")
    assert state.status_code == 200
    assert "logs" in state.json()


def test_removed_providers_return_404() -> None:
    assert client.get("/api/pms/hotels").status_code == 404
    assert client.get("/api/transfer/orders").status_code == 404
    assert client.get("/api/board/flights").status_code == 404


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


def test_dcs_push_flights_requires_airline_token() -> None:
    res = client.post("/api/dcs/push/flights", json={})
    assert res.status_code == 403
    assert res.json()["error"]["code"] == "AIRLINE_STAFF_REQUIRED"


def test_ui_and_swagger_protected() -> None:
    index = client.get("/")
    assert index.status_code == 200
    assert "Поставщик данных DCS" in index.text
    assert "SMS / Push шлюз" in index.text
    assert "Система отеля (PMS)" not in index.text
    assert "Служба трансфера" not in index.text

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
    assert client.get("/openapi.json", auth=("swagger", "skycare-docs-dev")).status_code == 200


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
    assert not (tmp_path / "seed_postgres.sql").exists()

    import json

    check_ins = json.loads((tmp_path / "check_ins.json").read_text(encoding="utf-8"))
    assert len(check_ins) == 30
    assert "TEL:+" in check_ins[0]["barcode"]
    assert check_ins[0]["passenger"]["phone"] in check_ins[0]["barcode"]
    assert "seed_sql" not in meta["files"]
