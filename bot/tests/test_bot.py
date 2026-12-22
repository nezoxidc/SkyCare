from __future__ import annotations

from pathlib import Path
import sqlite3
import sys
import time
from typing import Any

from fastapi.testclient import TestClient
import pytest

BOT_ROOT = Path(__file__).resolve().parents[1]
if str(BOT_ROOT) not in sys.path:
    sys.path.insert(0, str(BOT_ROOT))

from app.config import Settings
from app.helper_bot import (
    DEPARTED_OR_CLOSED,
    Failure,
    HelperBot,
    parse_booking_input,
    render,
    validate_base_url,
)
from app.main import create_app


class FakeTelegram:
    def __init__(self, webhook_url: str = "", username: str = "SkyCareTestBot") -> None:
        self.webhook_url = webhook_url
        self.username = username
        self.calls: list[tuple[str, dict[str, Any]]] = []
        self.sent: list[dict[str, Any]] = []

    def call(self, method: str, **body: Any) -> Any:
        self.calls.append((method, body))
        if method == "getMe":
            return {"id": 999, "username": self.username, "first_name": "SkyCareHelper"}
        if method == "getWebhookInfo":
            return {"url": self.webhook_url}
        if method == "deleteWebhook":
            self.webhook_url = ""
            return True
        if method in ("setMyCommands", "setMyName", "deleteMessage", "answerCallbackQuery"):
            return True
        if method == "sendMessage":
            self.sent.append(body)
            return {"message_id": len(self.sent)}
        if method == "getUpdates":
            return []
        return {}

    def send(self, chat: int | str, text: str, link: str | None = None) -> None:
        rows: list[list[dict[str, str]]] = []
        if link:
            rows.append([{"text": "📍 Отель на карте", "url": link}])
        rows.append([
            {"text": "Обновить", "callback_data": "status"},
            {"text": "Отписаться", "callback_data": "stop"},
        ])
        options: dict[str, Any] = {}
        if link or "Ваши услуги" in text:
            options["reply_markup"] = {"inline_keyboard": rows}
        self.call("sendMessage", chat_id=chat, text=text, protect_content=True, **options)


class FakeSkyCare:
    def __init__(self) -> None:
        self.subscribe_calls: list[tuple[str, str]] = []
        self.refresh_calls: list[tuple[str, str]] = []
        self.subscribe_handler = None
        self.refresh_handler = None

    def subscribe(self, pnr: str, surname: str) -> dict[str, Any]:
        self.subscribe_calls.append((pnr, surname))
        if self.subscribe_handler is None:
            raise AssertionError("subscribe_handler not configured")
        return self.subscribe_handler(pnr, surname)

    def refresh(self, case_id: str, token: str) -> dict[str, Any]:
        self.refresh_calls.append((case_id, token))
        if self.refresh_handler is None:
            raise AssertionError("refresh_handler not configured")
        return self.refresh_handler(case_id, token)


def _sample_case(
    *,
    case_id: str = "CASE-0001",
    case_token: str = "tok-initial",
    flight_number: str = "S71042",
    status: str = "delayed",
    delay_minutes: int = 240,
    pnr: str = "ABC123",
    surname: str = "ИВАНОВ",
    phone: str = "+79161234567",
    hotel_issued: bool = False,
) -> dict[str, Any]:
    services: list[dict[str, Any]] = []
    if hotel_issued:
        services.append(
            {
                "service_type": "hotel",
                "status": "issued",
                "provider_name": "Отель Домодедово Плаза",
                "provider_address": "г. Домодедово, ул. Авиационная, 10",
                "reference": "HTL-777",
            }
        )
    return {
        "id": case_id,
        "case_token": case_token,
        "status": "open",
        "passenger": {
            "surname": surname,
            "given_name": "Иван",
            "pnr": pnr,
            "seat": "12A",
            "phone": phone,
        },
        "flight": {
            "flight_number": flight_number,
            "origin": "DME",
            "destination": "OVB",
            "status": status,
            "delay_minutes": delay_minutes,
            "scheduled_departure": "2026-12-22T14:00:00",
            "actual_departure": "2026-12-22T18:00:00",
        },
        "entitlements": [
            {"service_type": "hotel", "entitled": True},
            {"service_type": "transfer", "entitled": True},
            {"service_type": "baggage", "entitled": False},
        ],
        "services": services,
    }


def test_standby_mode_when_token_unset(tmp_path: Path) -> None:
    cfg = Settings(
        telegram_bot_token="",
        telegram_default_chat_id="",
        max_bot_token="",
        max_api_url="",
        skycare_backend_url="http://backend:8080",
        subscribers_file="",
        skycare_db=str(tmp_path / "unused.sqlite3"),
        allow_demo_http=True,
    )
    app = create_app(cfg)
    with TestClient(app) as client:
        resp = client.get("/health")
        assert resp.status_code == 200
        body = resp.json()
        assert body["status"] == "ok"
        assert body["helper_bot_active"] is False
        assert body["bot_username"] is None
        assert body["subscribers_count"] == 0
        assert body["channels"] == {"telegram": False, "max": False}

        notify = client.post(
            "/webhook/notify",
            json={
                "recipient": "+79161234567",
                "phone": "+79161234567",
                "flight_number": "S71042",
                "event_type": "flight_delay",
                "title": "SkyCare: задержка рейса S71042",
                "text": "Рейс задержан на 240 мин.",
                "metadata": {"case_id": "CASE-0001", "flight_number": "S71042"},
            },
        )
        assert notify.status_code == 200
        data = notify.json()
        assert data["status"] == "accepted"
        assert all(item["status"] == "standby" for item in data["results"])
    assert not (tmp_path / "unused.sqlite3").exists()


def test_settings_tg_bot_token_alias(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("TELEGRAM_BOT_TOKEN", raising=False)
    monkeypatch.setenv("TG_BOT_TOKEN", "123456:DUMMY_TEST_TOKEN_ALIAS")
    monkeypatch.setenv("ALLOW_DEMO_HTTP", "1")
    monkeypatch.setenv("SKYCARE_URL", "http://backend:8080")
    cfg = Settings.from_env()
    assert cfg.telegram_bot_token == "123456:DUMMY_TEST_TOKEN_ALIAS"
    assert cfg.allow_demo_http is True
    assert cfg.skycare_backend_url == "http://backend:8080"


def test_validate_base_url_http_and_https() -> None:
    assert validate_base_url("http://backend:8080", allow_demo_http=True) == "http://backend:8080"
    assert validate_base_url("http://localhost:8080/", allow_demo_http=True) == "http://localhost:8080"
    assert validate_base_url("http://127.0.0.1:8080", allow_demo_http=True) == "http://127.0.0.1:8080"
    assert validate_base_url("http://78.17.125.69", allow_demo_http=True) == "http://78.17.125.69"
    assert validate_base_url("https://skycare.example.com/", allow_demo_http=False) == "https://skycare.example.com"

    with pytest.raises(ValueError):
        validate_base_url("http://backend:8080", allow_demo_http=False)
    with pytest.raises(ValueError):
        validate_base_url("http://localhost:8080", allow_demo_http=False)
    with pytest.raises(ValueError):
        validate_base_url("http://78.17.125.69", allow_demo_http=False)
    with pytest.raises(ValueError):
        validate_base_url("http://evil.example.com", allow_demo_http=True)


def test_render_msk_note_and_booking_parser() -> None:
    text, link = render(_sample_case(hotel_issued=True))
    assert "Время московское (МСК)." in text
    assert "Время местное" not in text
    assert link is not None and link.startswith("https://yandex.ru/maps/?text=")

    assert parse_booking_input("  abc123   иванов  ") == ("ABC123", "ИВАНОВ")
    assert parse_booking_input("c5lc6s\u00a0петрова-сидорова") == ("C5LC6S", "ПЕТРОВА-СИДОРОВА")
    assert parse_booking_input("onlypnr") is None


def test_sqlite_migration_subscribe_and_notify_event_matching(tmp_path: Path) -> None:
    db_path = tmp_path / "nested" / "skycare.sqlite3"
    db_path.parent.mkdir(parents=True, exist_ok=True)
    # Create legacy schema without flight_number/pnr/last_name/phone to verify safe ALTER TABLE migration
    legacy = sqlite3.connect(db_path)
    legacy.executescript(
        """
        CREATE TABLE subs(
            chat INTEGER PRIMARY KEY, cid TEXT, token TEXT, fingerprint TEXT,
            due INTEGER, until_ts INTEGER, failures INTEGER
        );
        INSERT INTO subs VALUES(500, 'CASE-LEGACY', 'tok-leg', 'old-fp', 0, 9999999999, 0);
        """
    )
    legacy.close()

    tg = FakeTelegram()
    sky = FakeSkyCare()
    cases_by_id: dict[str, dict[str, Any]] = {
        "CASE-0001": _sample_case(case_id="CASE-0001", flight_number="S71042", phone="+79161234567", delay_minutes=120),
        "CASE-0002": _sample_case(case_id="CASE-0002", flight_number="S72000", pnr="XYZ999", surname="ПЕТРОВ", phone="+79039876543", delay_minutes=60),
    }
    sky.subscribe_handler = lambda pnr, surname: cases_by_id["CASE-0001"] if pnr == "ABC123" else cases_by_id["CASE-0002"]
    sky.refresh_handler = lambda cid, tok: cases_by_id[cid]

    bot = HelperBot(str(db_path), tg, sky, interval=60, booking=True)
    try:
        # Legacy row survived migration + new columns exist
        cols = {row["name"] for row in bot.db.execute("PRAGMA table_info(subs)").fetchall()}
        assert {"flight_number", "pnr", "last_name", "phone"}.issubset(cols)
        assert bot.subscribers_count() == 1

        # Subscribe chat 101 via lowercase cyrillic PNR + SURNAME
        bot.handle(
            {
                "message": {
                    "message_id": 11,
                    "chat": {"id": 101, "type": "private"},
                    "from": {"id": 101},
                    "text": "  abc123   иванов ",
                }
            }
        )
        # Subscribe chat 202 to another flight
        bot.handle(
            {
                "message": {
                    "message_id": 12,
                    "chat": {"id": 202, "type": "private"},
                    "from": {"id": 202},
                    "text": "xyz999 петров",
                }
            }
        )

        # User PNR messages deleted
        delete_calls = [body for method, body in tg.calls if method == "deleteMessage"]
        assert len(delete_calls) == 2

        # Persisted metadata in SQLite
        row101 = bot.db.execute("SELECT * FROM subs WHERE chat=101").fetchone()
        assert row101["flight_number"] == "S71042"
        assert row101["pnr"] == "ABC123"
        assert row101["last_name"] == "ИВАНОВ"
        assert row101["phone"] == "+79161234567"

        tg.sent.clear()

        # 1) Match by flight_number after delay grows
        cases_by_id["CASE-0001"] = _sample_case(
            case_id="CASE-0001", flight_number="S71042", phone="+79161234567", delay_minutes=300
        )
        res1 = bot.notify_event(flight_number="s71042")
        assert res1["matched"] == 1
        assert res1["notified"] == [101]
        assert len(tg.sent) == 1
        assert tg.sent[0]["chat_id"] == 101
        assert tg.sent[0]["protect_content"] is True
        assert "Время московское (МСК)." in tg.sent[0]["text"]
        assert "5 ч" in tg.sent[0]["text"]

        # Duplicate webhook with unchanged state -> deduplicated by SHA-256 fingerprint
        res_dup = bot.notify_event(flight_number="S71042")
        assert res_dup["notified"] == []
        assert res_dup["unchanged"] == [101]
        assert len(tg.sent) == 1

        # 2) Match by case_id after hotel is issued
        cases_by_id["CASE-0001"] = _sample_case(
            case_id="CASE-0001",
            flight_number="S71042",
            phone="+79161234567",
            delay_minutes=300,
            hotel_issued=True,
        )
        res2 = bot.notify_event(case_id="CASE-0001")
        assert res2["notified"] == [101]
        assert len(tg.sent) == 2
        keyboard = tg.sent[1]["reply_markup"]["inline_keyboard"]
        assert keyboard[0][0]["text"] == "📍 Отель на карте"
        assert "yandex.ru/maps" in keyboard[0][0]["url"]

        # 3) Match by phone (8-prefix normalized to +7)
        cases_by_id["CASE-0002"] = _sample_case(
            case_id="CASE-0002",
            flight_number="S72000",
            pnr="XYZ999",
            surname="ПЕТРОВ",
            phone="+79039876543",
            delay_minutes=180,
        )
        res3 = bot.notify_event(phone="8 (903) 987-65-43")
        assert res3["matched"] == 1
        assert res3["notified"] == [202]
    finally:
        bot.close()


def test_auto_renew_on_401_and_departed_404_410_cleanup(tmp_path: Path) -> None:
    db_path = tmp_path / "renew.sqlite3"
    tg = FakeTelegram()
    sky = FakeSkyCare()

    initial = _sample_case(case_id="CASE-R1", case_token="tok-old", delay_minutes=90)
    renewed = _sample_case(case_id="CASE-R1", case_token="tok-fresh", delay_minutes=210)

    sky.subscribe_handler = lambda pnr, surname: renewed
    refresh_state = {"mode": "401"}

    def refresh_handler(cid: str, tok: str) -> dict[str, Any]:
        if refresh_state["mode"] == "401":
            raise Failure(401, "UNAUTHORIZED")
        if refresh_state["mode"] == "404":
            raise Failure(404, "FLIGHT_NOT_FOUND")
        if refresh_state["mode"] == "410":
            raise Failure(410, "CASE_EXPIRED")
        return renewed

    sky.refresh_handler = refresh_handler

    bot = HelperBot(str(db_path), tg, sky, interval=60, booking=True)
    try:
        bot.push(301, initial, "tok-old", force=True, pnr="ABC123", last_name="ИВАНОВ")
        tg.sent.clear()

        # 401 -> auto-renew via scan/booking once and push updated card
        outcome = bot.refresh(301)
        assert outcome == "sent"
        assert sky.subscribe_calls == [("ABC123", "ИВАНОВ")]
        row = bot.db.execute("SELECT token FROM subs WHERE chat=301").fetchone()
        assert row["token"] == "tok-fresh"
        assert len(tg.sent) == 1
        assert "3 ч 30 мин" in tg.sent[0]["text"]

        # 404 FLIGHT_NOT_FOUND -> one final message + subscription deleted
        tg.sent.clear()
        refresh_state["mode"] = "404"
        outcome_404 = bot.refresh(301)
        assert outcome_404 == "removed"
        assert bot.subscribers_count() == 0
        assert len(tg.sent) == 1
        assert tg.sent[0]["text"] == DEPARTED_OR_CLOSED

        # 410 CASE_EXPIRED -> one final message + subscription deleted
        bot.push(302, initial, "tok-old", force=True, pnr="DEF456", last_name="СИДОРОВ")
        tg.sent.clear()
        refresh_state["mode"] = "410"
        outcome_410 = bot.refresh(302)
        assert outcome_410 == "removed"
        assert bot.subscribers_count() == 0
        assert len(tg.sent) == 1
        assert tg.sent[0]["text"] == DEPARTED_OR_CLOSED
    finally:
        bot.close()


def test_startup_webhook_auto_cleanup_and_invite_code_gate(tmp_path: Path) -> None:
    tg = FakeTelegram(webhook_url="https://old.example.com/webhook", username="SkyCareHelperBot")
    sky = FakeSkyCare()
    bot = HelperBot(str(tmp_path / "gate.sqlite3"), tg, sky, interval=60, booking=True, invite_code="SECRET42")
    try:
        profile = bot.prepare_polling()
        assert profile["username"] == "SkyCareHelperBot"
        assert bot.bot_username == "SkyCareHelperBot"
        delete_wh = [body for method, body in tg.calls if method == "deleteWebhook"]
        assert delete_wh == [{"drop_pending_updates": False}]

        # Unauthorized chat blocked
        bot.handle(
            {
                "message": {
                    "message_id": 1,
                    "chat": {"id": 777, "type": "private"},
                    "from": {"id": 777},
                    "text": "/subscribe",
                }
            }
        )
        assert "Доступ ограничен" in tg.sent[-1]["text"]

        # Valid invite code authorizes chat
        bot.handle(
            {
                "message": {
                    "message_id": 2,
                    "chat": {"id": 777, "type": "private"},
                    "from": {"id": 777},
                    "text": "/start SECRET42",
                }
            }
        )
        assert "SkyCareHelper" in tg.sent[-1]["text"]
    finally:
        bot.close()


def test_webhook_notify_endpoint_triggers_helper_bot_instant_push(tmp_path: Path) -> None:
    tg = FakeTelegram(username="SkyCareLiveBot")
    sky = FakeSkyCare()
    initial = _sample_case(case_id="CASE-0001", flight_number="S71042", delay_minutes=60)
    updated = _sample_case(case_id="CASE-0001", flight_number="S71042", delay_minutes=480, hotel_issued=True)
    sky.refresh_handler = lambda cid, tok: updated

    bot = HelperBot(str(tmp_path / "api.sqlite3"), tg, sky, interval=60, booking=True)
    bot.bot_username = "SkyCareLiveBot"
    bot.push(901, initial, "tok-1", force=True, pnr="ABC123", last_name="ИВАНОВ")
    tg.sent.clear()

    cfg = Settings(
        telegram_bot_token="",
        telegram_default_chat_id="",
        max_bot_token="",
        max_api_url="",
        skycare_backend_url="http://backend:8080",
        subscribers_file="",
        skycare_db=str(tmp_path / "api.sqlite3"),
        allow_demo_http=True,
    )
    app = create_app(cfg, helper_bot=bot, start_helper_polling=False)
    try:
        with TestClient(app) as client:
            health = client.get("/health")
            assert health.status_code == 200
            hb = health.json()
            assert hb["helper_bot_active"] is True
            assert hb["bot_username"] == "SkyCareLiveBot"
            assert hb["subscribers_count"] == 1

            t0 = time.monotonic()
            resp = client.post(
                "/webhook/notify",
                json={
                    "recipient": "+79161234567",
                    "phone": "+79161234567",
                    "flight_number": "S71042",
                    "flight_date": "2026-12-21",
                    "event_type": "flight_delay",
                    "title": "SkyCare: задержка рейса S71042",
                    "text": "Рейс S71042 задержан на 480 мин.",
                    "metadata": {
                        "legacy_channel": "sms",
                        "event_type": "flight_delay",
                        "flight_id": "FL-42",
                        "flight_number": "S71042",
                        "flight_date": "2026-12-21",
                        "delay_minutes": 480,
                        "phone": "+79161234567",
                        "case_id": "CASE-0001",
                    },
                },
            )
            elapsed = time.monotonic() - t0
            assert resp.status_code == 200
            assert elapsed < 1.0
            body = resp.json()
            assert body["status"] == "accepted"
            assert body["helper_bot"]["matched"] == 1
            assert body["helper_bot"]["notified"] == [901]

            assert len(tg.sent) == 1
            assert tg.sent[0]["chat_id"] == 901
            assert "8 ч" in tg.sent[0]["text"]
            assert "Время московское (МСК)." in tg.sent[0]["text"]
            assert "Отель Домодедово Плаза" in tg.sent[0]["text"]

            # Also verify channel/subject/body payload format with recipient=case:<id>
            sky.refresh_handler = lambda cid, tok: _sample_case(
                case_id="CASE-0001", flight_number="S71042", delay_minutes=540, hotel_issued=True
            )
            resp2 = client.post(
                "/webhook/notify",
                json={
                    "channel": "telegram",
                    "recipient": "case:CASE-0001",
                    "subject": "Обновление задержки",
                    "body": "Задержка увеличена до 9 ч",
                    "metadata": {"event_type": "flight_delay"},
                },
            )
            assert resp2.status_code == 200
            assert resp2.json()["helper_bot"]["notified"] == [901]
            assert len(tg.sent) == 2
            assert "9 ч" in tg.sent[1]["text"]
    finally:
        bot.close()


def test_commands_callbacks_rate_limit_and_background_lifecycle(tmp_path: Path) -> None:
    tg = FakeTelegram(username="SkyCareLoopBot")
    sky = FakeSkyCare()
    sky.subscribe_handler = lambda pnr, surname: _sample_case(case_id="CASE-C1", pnr=pnr, surname=surname)
    sky.refresh_handler = lambda cid, tok: _sample_case(case_id="CASE-C1", delay_minutes=300)

    bot = HelperBot(str(tmp_path / "cmds.sqlite3"), tg, sky, interval=60, booking=True)
    try:
        # /ping and /help
        bot.handle({"message": {"message_id": 1, "chat": {"id": 401, "type": "private"}, "from": {"id": 401}, "text": "/ping"}})
        assert tg.sent[-1]["text"] == "На связи ✅"

        bot.handle({"message": {"message_id": 2, "chat": {"id": 401, "type": "private"}, "from": {"id": 401}, "text": "/help"}})
        assert "/subscribe" in tg.sent[-1]["text"]

        # First booking subscribe succeeds, immediate second hit rate-limited
        bot.handle({"message": {"message_id": 3, "chat": {"id": 401, "type": "private"}, "from": {"id": 401}, "text": "/subscribe ABC123 IVANOV"}})
        assert bot.subscribers_count() == 1

        bot.handle({"message": {"message_id": 4, "chat": {"id": 401, "type": "private"}, "from": {"id": 401}, "text": "ABC123 IVANOV"}})
        assert "Подождите 10 секунд" in tg.sent[-1]["text"]

        # Inline callback "status" refreshes card, "stop" unsubscribes
        bot.handle(
            {
                "callback_query": {
                    "id": "cb-1",
                    "from": {"id": 401},
                    "data": "status",
                    "message": {"chat": {"id": 401, "type": "private"}},
                }
            }
        )
        assert "5 ч" in tg.sent[-1]["text"]

        bot.handle(
            {
                "callback_query": {
                    "id": "cb-2",
                    "from": {"id": 401},
                    "data": "stop",
                    "message": {"chat": {"id": 401, "type": "private"}},
                }
            }
        )
        assert bot.subscribers_count() == 0
        assert "Подписка удалена" in tg.sent[-1]["text"]

        # Background polling thread starts and stops cleanly via FastAPI lifespan
        cfg = Settings(
            telegram_bot_token="",
            telegram_default_chat_id="",
            max_bot_token="",
            max_api_url="",
            skycare_backend_url="http://backend:8080",
            subscribers_file="",
            skycare_db=str(tmp_path / "cmds.sqlite3"),
            allow_demo_http=True,
        )
        app = create_app(cfg, helper_bot=bot, start_helper_polling=True)
        with TestClient(app) as client:
            health = client.get("/health").json()
            assert health["helper_bot_active"] is True
            assert health["bot_username"] == "SkyCareLoopBot"
            assert bot.is_running is True
        assert bot.is_running is False
    finally:
        bot.close()

