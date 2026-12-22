from __future__ import annotations

from datetime import datetime
import hashlib
from http.client import HTTPException
import json
import logging
import os
from pathlib import Path
import re
import secrets
import sqlite3
import ssl
import sys
import threading
import time
from typing import Any
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlparse
from urllib.request import HTTPRedirectHandler, HTTPSHandler, Request, build_opener

from app.subscribers import normalize_phone

logger = logging.getLogger("skycare.bot.helper")

TYPES = {
    "hotel": "🏨 Отель",
    "transfer": "🚌 Трансфер",
    "baggage": "🧳 Хранение багажа",
}
STATUSES = {
    "issued": "оформлено",
    "redeemed": "услуга получена",
    "completed": "завершено",
    "cancelled": "отменено",
    "manual_required": "нужна помощь сотрудника",
}

EXPIRED = "Доступ к рейсу истёк. Уведомления остановлены. Подключите рейс заново."
DEPARTED_OR_CLOSED = "✈️ Рейс уже вылетел или обращение закрыто. Уведомления отключены."
BOT_NAME = "SkyCareHelper"
COMMANDS = {
    "start": "Начать работу",
    "subscribe": "Подключить рейс",
    "status": "Проверить рейс и услуги",
    "stop": "Отключить уведомления",
    "help": "Подсказка по командам",
    "ping": "Проверить связь с ботом",
}
HELP = "\n".join(f"/{cmd} — {label}" for cmd, label in COMMANDS.items())
INTRO = (
    f"✈️ {BOT_NAME} · Автоматические уведомления\n\n"
    "После подключения я сам сообщу о задержке, доступных услугах и месте назначения. "
    "Для отключения отправьте /stop. Текущая сводка — /status.\n\n"
)

ALLOWED_DEMO_HTTP_HOSTS = frozenset({
    "backend",
    "localhost",
    "127.0.0.1",
    "::1",
    "78.17.125.69",
})
DEPARTED_ERROR_CODES = frozenset({
    "FLIGHT_NOT_FOUND",
    "CASE_EXPIRED",
    "CASE_NOT_FOUND",
})

_TOKEN_RE = re.compile(r"^[0-9]+:[A-Za-z0-9_-]+$")
_BOOKING_RE = re.compile(r"^([A-Z0-9]{5,7})\s+([A-ZА-ЯЁ'\-]{1,60}(?:\s+[A-ZА-ЯЁ'\-]{1,60})?)$")


def normalize(data: Any) -> Any:
    if isinstance(data, dict):
        return {re.sub(r"(?<!^)(?=[A-Z])", "_", k).lower(): normalize(v) for k, v in data.items()}
    if isinstance(data, list):
        return [normalize(v) for v in data]
    return data


def stamp(value: Any) -> str:
    if not value:
        return "уточняется"
    try:
        raw = str(value).strip()
        if raw.endswith("Z"):
            raw = raw[:-1] + "+00:00"
        return datetime.fromisoformat(raw).strftime("%d.%m в %H:%M")
    except (ValueError, TypeError):
        return "уточняется"


def clean(value: Any) -> str:
    return " ".join(str(value or "").split())[:220]


def duration(minutes: int) -> str:
    hours, rest = divmod(minutes, 60)
    return " ".join(x for x in [f"{hours} ч" if hours else "", f"{rest} мин" if rest else ""] if x)


def digest(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def is_valid_bot_token(token: str) -> bool:
    return bool(token and _TOKEN_RE.fullmatch(token.strip()))


def parse_booking_input(text: str) -> tuple[str, str] | None:
    cleaned = " ".join((text or "").replace("\u00a0", " ").replace("’", "'").strip().split())
    if not cleaned:
        return None
    match = _BOOKING_RE.fullmatch(cleaned.upper())
    if not match:
        return None
    return match.group(1), match.group(2)


def validate_base_url(base_url: str, allow_demo_http: bool | None = None) -> str:
    base = (base_url or "").strip().rstrip("/")
    parsed = urlparse(base)
    hostname = (parsed.hostname or "").lower()
    if not hostname or parsed.scheme not in ("http", "https"):
        raise ValueError("Укажите корректный SKYCARE_URL (https://... или разрешённый локальный HTTP).")
    if parsed.scheme == "https":
        return base
    allow = (
        allow_demo_http
        if allow_demo_http is not None
        else os.getenv("ALLOW_DEMO_HTTP", "0").strip() == "1"
    )
    if allow and hostname in ALLOWED_DEMO_HTTP_HOSTS:
        return base
    raise ValueError(
        "Укажите SKYCARE_URL с HTTPS. Для локального/Docker HTTP задайте ALLOW_DEMO_HTTP=1."
    )


def render(case: dict[str, Any]) -> tuple[str, str | None]:
    flight = case["flight"]
    number = clean(flight["flight_number"])
    route = f'{clean(flight.get("origin"))} → {clean(flight.get("destination"))}'
    delay = max(0, int(flight.get("delay_minutes") or 0))
    status = flight.get("status")
    if status == "cancelled":
        title = f"Рейс {number} отменён"
    elif status == "departed":
        title = f"Рейс {number} вылетел"
    elif status == "delayed" or delay:
        title = f"🕒 Рейс {number} задержан" + (f" на {duration(delay)}" if delay else "")
    elif status == "scheduled":
        title = f"✈️ Рейс {number} по расписанию"
    else:
        title = f"✈️ Рейс {number} · статус уточняется"
    lines = [title, route, "По расписанию — " + stamp(flight.get("scheduled_departure"))]
    if status not in ("cancelled", "departed") and (delay or status == "delayed"):
        lines.append("Новый вылет — " + stamp(flight.get("actual_departure")))
    lines.extend(["Время московское (МСК).", "", "Ваши услуги"])
    rights = {r["service_type"]: r.get("entitled") for r in case.get("entitlements") or []}
    services: dict[str, dict[str, Any]] = {}
    for item in case.get("services") or []:
        kind = item["service_type"]
        if item.get("status") != "cancelled" or services.get(kind, {}).get("status") in (None, "cancelled"):
            services[kind] = item
    address = None
    help_needed = False
    pending = False
    for kind, name in TYPES.items():
        item = services.get(kind, {})
        state = item.get("status")
        if not state:
            right = rights.get(kind)
            label = {True: "положено, ещё не оформлено", False: "не положено"}.get(right, "нет данных")
            pending |= right is True
        else:
            label = STATUSES.get(state, "статус уточняется")
            help_needed |= state == "manual_required"
        lines.append(f"\n{name} — {label}")
        if state != "issued":
            continue
        provider = clean(item.get("provider_name"))
        place = clean(item.get("provider_address"))
        if provider:
            lines.append(provider)
        if place:
            lines.append(("Адрес отеля" if kind == "hotel" else "Адрес по заявке") + " — " + place)
            if kind == "hotel":
                address = place
        if kind == "transfer" and item.get("pickup_point"):
            lines.append("Место сбора — " + clean(item["pickup_point"]))
        if item.get("scheduled_at"):
            lines.append("Время — " + stamp(item["scheduled_at"]))
        if item.get("reference"):
            lines.append("Номер — " + clean(item["reference"]))
        if item.get("note"):
            lines.append(clean(item["note"]))
        if kind == "transfer" and not item.get("pickup_point") and not item.get("note"):
            lines.append("Точка сбора не указана. Уточните её на стойке авиакомпании.")
        if kind != "transfer" and not place:
            lines.append("Адрес пока не указан. Уточните его на стойке авиакомпании.")
    if pending:
        lines.append("\nОформите доступные услуги в приложении SkyCare или обратитесь на стойку авиакомпании.")
    if help_needed:
        lines.append("\nДля ручного оформления обратитесь на стойку авиакомпании.")
    if address:
        if services.get("transfer", {}).get("status") == "issued":
            lines.append("\nСначала пройдите к месту сбора на трансфер. Карта показывает сам отель.")
        else:
            lines.append("\nУточните способ проезда до отеля у авиакомпании.")
    return "\n".join(lines), ("https://yandex.ru/maps/?text=" + quote(address, safe="") if address else None)


class Failure(Exception):
    def __init__(self, status: int = 0, code: str = "", retry: int = 0):
        self.status, self.code, self.retry = status, code, retry
        super().__init__(str(status))


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def make_opener():
    ctx = ssl.create_default_context()
    if sys.platform == "darwin" and not ctx.get_ca_certs() and Path("/etc/ssl/cert.pem").is_file():
        ctx.load_verify_locations(cafile="/etc/ssl/cert.pem")
    return build_opener(NoRedirect, HTTPSHandler(context=ctx))


opener = make_opener()


def request(url: str, data: dict[str, Any] | None = None, token: str | None = None, timeout: float = 12) -> dict[str, Any]:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = Request(url, None if data is None else json.dumps(data).encode("utf-8"), headers)
    try:
        with opener.open(req, timeout=timeout) as response:
            result = json.load(response)
            if not isinstance(result, dict):
                raise Failure()
            return result
    except HTTPError as exc:
        try:
            body = json.loads(exc.read())
            code = (body.get("error") or {}).get("code", "") if isinstance(body, dict) else ""
            retry = int((body.get("parameters") or {}).get("retry_after", 0)) if isinstance(body, dict) else 0
        except (ValueError, TypeError, AttributeError):
            code, retry = "", 0
        raise Failure(exc.code, code, retry) from None
    except (OSError, URLError, HTTPException, ValueError):
        raise Failure() from None


class TelegramClient:
    def __init__(self, token: str):
        self.base = "https://api.telegram.org/bot" + token.strip() + "/"

    def call(self, method: str, **body: Any) -> Any:
        response = request(self.base + method, body, timeout=40)
        if not response.get("ok"):
            raise Failure(int(response.get("error_code") or 0))
        return response["result"]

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


Telegram = TelegramClient


class SkyCareClient:
    def __init__(
        self,
        base: str,
        login: str,
        password: str,
        *,
        allow_demo_http: bool | None = None,
        timeout: float = 12.0,
    ):
        validated = validate_base_url(base, allow_demo_http=allow_demo_http)
        self.base = validated.rstrip("/") + "/api/v1/"
        self.credentials = {"login": login, "password": password}
        self.timeout = timeout
        self.token: str | None = None
        self._token_lock = threading.Lock()

    def _ensure_token(self) -> str:
        with self._token_lock:
            if self.token:
                return self.token
            auth = normalize(request(self.base + "auth/login", self.credentials, timeout=self.timeout))
            if auth.get("role") != "passenger_terminal" or not auth.get("access_token"):
                raise Failure(403, "FORBIDDEN")
            self.token = str(auth["access_token"])
            return self.token

    def subscribe(self, pnr: str, surname: str) -> dict[str, Any]:
        for attempt in range(2):
            token = self._ensure_token()
            try:
                return normalize(
                    request(
                        self.base + "scan/booking",
                        {"pnr": pnr, "last_name": surname},
                        token=token,
                        timeout=self.timeout,
                    )
                )
            except Failure as exc:
                if exc.status != 401 or attempt:
                    raise
                with self._token_lock:
                    self.token = None
        raise Failure(401, "UNAUTHORIZED")

    def refresh(self, case_id: str, token: str) -> dict[str, Any]:
        return normalize(
            request(
                self.base + "cases/" + quote(case_id, safe=""),
                token=token,
                timeout=self.timeout,
            )
        )


SkyCare = SkyCareClient


def subscription_error(err: Failure, invite: bool = False) -> str:
    if invite and err.status in (401, 403, 404, 410):
        return "Срок доступа по ссылке истёк. Запросите новую ссылку SkyCare."
    if err.status in (401, 403):
        return "SkyCare отклонил доступ бота. Администратору нужно проверить учётную запись терминала."
    if err.code == "PASSENGER_NOT_IN_DCS":
        return (
            "SkyCare не нашёл действующую регистрацию по этой брони и фамилии. "
            "Проверьте код и фамилию как в талоне. Если всё верно, уточните у авиакомпании, "
            "есть ли регистрация в системе DCS. [PASSENGER_NOT_IN_DCS]"
        )
    if err.code == "FLIGHT_NOT_FOUND":
        return "В расписании SkyCare нет рейса на дату талона. Уточните данные рейса у авиакомпании. [FLIGHT_NOT_FOUND]"
    if err.status in (400, 422):
        return "SkyCare отклонил формат данных. Отправьте код брони и фамилию через пробел. Пример — ABC123 IVANOV."
    if err.status == 429:
        return "Слишком много попыток. Попробуйте через минуту."
    if not err.status:
        return "Нет ответа от SkyCare. Попробуйте подключить рейс позже."
    return f"SkyCare не смог обработать запрос (HTTP {err.status}). Попробуйте позже."


def _is_departed_or_closed_error(err: Failure) -> bool:
    return err.status in (404, 410) or err.code in DEPARTED_ERROR_CODES


class HelperBot:
    def __init__(
        self,
        path: str,
        tg: TelegramClient | None,
        sky: SkyCareClient | None,
        interval: int = 60,
        booking: bool = False,
        invite_code: str = "",
    ):
        self.path = path
        self.tg = tg
        self.sky = sky
        self.interval = max(1, int(interval))
        self.booking = booking
        self.invite_code = (invite_code or "").strip()
        self.bot_username: str | None = None
        self._db_lock = threading.RLock()
        self._chat_locks_guard = threading.Lock()
        self._chat_locks: dict[int, threading.Lock] = {}
        self._stop_event = threading.Event()
        self._thread: threading.Thread | None = None
        self._polling_ready = False
        self.attempts: dict[int, int] = {}

        if path != ":memory:":
            parent = os.path.dirname(os.path.abspath(path))
            if parent:
                os.makedirs(parent, exist_ok=True)

        self.db = sqlite3.connect(path, isolation_level=None, check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._db_lock:
            self.db.executescript(
                """
                PRAGMA busy_timeout=5000;
                PRAGMA secure_delete=ON;
                CREATE TABLE IF NOT EXISTS subs(
                    chat INTEGER PRIMARY KEY,
                    cid TEXT,
                    token TEXT,
                    fingerprint TEXT,
                    due INTEGER,
                    until_ts INTEGER,
                    failures INTEGER,
                    flight_number TEXT,
                    pnr TEXT,
                    last_name TEXT,
                    phone TEXT
                );
                CREATE TABLE IF NOT EXISTS invites(
                    hash TEXT PRIMARY KEY,
                    cid TEXT,
                    token TEXT,
                    expires INTEGER
                );
                CREATE TABLE IF NOT EXISTS cursor(
                    id INTEGER PRIMARY KEY,
                    offset INTEGER
                );
                CREATE TABLE IF NOT EXISTS authorized_chats(
                    chat INTEGER PRIMARY KEY,
                    authorized_at INTEGER
                );
                INSERT OR IGNORE INTO cursor VALUES(1, 0);
                """
            )
            existing_cols = {
                row["name"]
                for row in self.db.execute("PRAGMA table_info(subs)").fetchall()
            }
            for col in ("flight_number", "pnr", "last_name", "phone"):
                if col not in existing_cols:
                    self.db.execute(f"ALTER TABLE subs ADD COLUMN {col} TEXT")
            self.db.executescript(
                """
                CREATE INDEX IF NOT EXISTS idx_subs_cid ON subs(cid);
                CREATE INDEX IF NOT EXISTS idx_subs_flight_number ON subs(flight_number);
                CREATE INDEX IF NOT EXISTS idx_subs_phone ON subs(phone);
                """
            )

    def _chat_lock(self, chat: int) -> threading.Lock:
        with self._chat_locks_guard:
            lock = self._chat_locks.get(chat)
            if lock is None:
                lock = threading.Lock()
                self._chat_locks[chat] = lock
            return lock

    @property
    def is_running(self) -> bool:
        return bool(self._thread and self._thread.is_alive())

    def subscribers_count(self) -> int:
        with self._db_lock:
            row = self.db.execute("SELECT COUNT(*) AS cnt FROM subs").fetchone()
            return int(row["cnt"]) if row else 0

    def close(self) -> None:
        with self._db_lock:
            try:
                self.db.close()
            except sqlite3.Error:
                pass

    def invite(self, cid: str, token: str) -> str:
        if not cid or not token:
            raise ValueError("Нужны id и case_token")
        code = secrets.token_urlsafe(24)
        with self._db_lock:
            self.db.execute(
                "INSERT INTO invites VALUES(?,?,?,?)",
                (digest(code), cid, token, int(time.time()) + 600),
            )
        return code

    def _is_chat_authorized(self, chat: int) -> bool:
        if not self.invite_code:
            return True
        with self._db_lock:
            if self.db.execute("SELECT 1 FROM authorized_chats WHERE chat=?", (chat,)).fetchone():
                return True
            if self.db.execute("SELECT 1 FROM subs WHERE chat=?", (chat,)).fetchone():
                return True
        return False

    def _authorize_chat(self, chat: int) -> None:
        with self._db_lock:
            self.db.execute(
                "INSERT OR REPLACE INTO authorized_chats(chat, authorized_at) VALUES(?, ?)",
                (chat, int(time.time())),
            )

    def stop(self, chat: int) -> None:
        with self._db_lock:
            self.db.execute("DELETE FROM subs WHERE chat=?", (chat,))
            self.attempts.pop(chat, None)

    def _safe_send(self, chat: int, text: str, link: str | None = None) -> None:
        if not self.tg:
            return
        try:
            self.tg.send(chat, text, link)
        except Failure as err:
            logger.warning("Failed to send Telegram message to chat=%s (HTTP %s)", chat, err.status)

    def push(
        self,
        chat: int,
        case: dict[str, Any],
        token: str | None = None,
        force: bool = False,
        *,
        pnr: str | None = None,
        last_name: str | None = None,
    ) -> str:
        cid = case.get("id")
        resolved_token = case.get("case_token") or token
        if not resolved_token or not cid or not case.get("flight"):
            raise Failure()
        if case.get("status") in ("closed", "expired"):
            raise Failure(410, "CASE_EXPIRED")

        text, link = render(case)
        fp = digest(text + (link or ""))

        with self._db_lock:
            row = self.db.execute("SELECT * FROM subs WHERE chat=?", (chat,)).fetchone()

        now = int(time.time())
        should_send = force or not row or fp != row["fingerprint"]
        if should_send and self.tg:
            self.tg.send(chat, text, link)

        if case["flight"].get("status") == "departed":
            self.stop(chat)
            return "departed"

        passenger = case.get("passenger") or {}
        flight_number = (
            clean((case.get("flight") or {}).get("flight_number")).upper()
            or (row["flight_number"] if row else None)
        )
        saved_pnr = (
            (pnr or passenger.get("pnr") or (row["pnr"] if row else "") or "").strip().upper()
            or None
        )
        saved_last_name = (
            (
                last_name
                or passenger.get("surname")
                or passenger.get("last_name")
                or (row["last_name"] if row else "")
                or ""
            ).strip()
            or None
        )
        saved_phone = (
            (passenger.get("phone") or (row["phone"] if row else "") or "").strip()
            or None
        )
        end = row["until_ts"] if row and row["cid"] == cid else now + 48 * 3600

        with self._db_lock:
            self.db.execute(
                """
                INSERT OR REPLACE INTO subs(
                    chat, cid, token, fingerprint, due, until_ts, failures,
                    flight_number, pnr, last_name, phone
                ) VALUES(?,?,?,?,?,?,0,?,?,?,?)
                """,
                (
                    chat,
                    cid,
                    resolved_token,
                    fp,
                    now + self.interval,
                    end,
                    flight_number,
                    saved_pnr,
                    saved_last_name,
                    saved_phone,
                ),
            )
        return "sent" if should_send else "unchanged"

    def _try_renew_case(self, row: sqlite3.Row) -> tuple[dict[str, Any], str]:
        if not self.sky:
            raise Failure(401, "UNAUTHORIZED")
        pnr = (row["pnr"] or "").strip()
        last_name = (row["last_name"] or "").strip()
        if not (self.booking and pnr and last_name):
            raise Failure(401, "UNAUTHORIZED")
        logger.info("Renewing expired case_token via scan/booking for chat=%s", row["chat"])
        renewed = self.sky.subscribe(pnr, last_name)
        new_token = renewed.get("case_token")
        new_cid = renewed.get("id") or row["cid"]
        if renewed.get("flight"):
            if not new_token:
                raise Failure(401, "UNAUTHORIZED")
            return renewed, str(new_token)
        if new_token and new_cid:
            refreshed = self.sky.refresh(str(new_cid), str(new_token))
            return refreshed, str(refreshed.get("case_token") or new_token)
        raise Failure(401, "UNAUTHORIZED")

    def refresh(self, chat: int, force: bool = False) -> str:
        with self._chat_lock(chat):
            with self._db_lock:
                row = self.db.execute("SELECT * FROM subs WHERE chat=?", (chat,)).fetchone()
            if not row:
                if force:
                    self._safe_send(chat, "Рейс пока не подключён. Нажмите /subscribe.")
                return "not_found"

            now = int(time.time())
            active_token = row["token"]
            try:
                if row["until_ts"] <= now:
                    raise Failure(410, "CASE_EXPIRED")
                if not self.sky:
                    raise Failure()
                try:
                    case = self.sky.refresh(row["cid"], row["token"])
                    if case.get("id") != row["cid"]:
                        raise Failure()
                except Failure as err:
                    if err.status == 401 and self.booking and row["pnr"] and row["last_name"]:
                        case, active_token = self._try_renew_case(row)
                    else:
                        raise
            except Failure as err:
                if _is_departed_or_closed_error(err):
                    self.stop(chat)
                    self._safe_send(chat, DEPARTED_OR_CLOSED)
                    return "removed"
                if err.status in (401, 403):
                    self.stop(chat)
                    self._safe_send(chat, EXPIRED)
                    return "expired"
                self.defer(row, err)
                if force or row["failures"] == 2:
                    self._safe_send(chat, "SkyCare временно недоступен. Я повторю проверку автоматически.")
                return "deferred"

            try:
                return self.push(
                    chat,
                    case,
                    active_token,
                    force,
                    pnr=row["pnr"],
                    last_name=row["last_name"],
                )
            except Failure as err:
                if err.status == 403:
                    self.stop(chat)
                    return "removed"
                if _is_departed_or_closed_error(err):
                    self.stop(chat)
                    self._safe_send(chat, DEPARTED_OR_CLOSED)
                    return "removed"
                self.defer(row, err)
                return "deferred"

    def defer(self, row: sqlite3.Row, err: Failure) -> None:
        seconds = max(err.retry, min(600, self.interval * (2 ** min(4, row["failures"]))))
        with self._db_lock:
            self.db.execute(
                "UPDATE subs SET due=?, failures=failures+1 WHERE chat=?",
                (int(time.time()) + seconds, row["chat"]),
            )

    def tick(self) -> None:
        now = int(time.time())
        with self._db_lock:
            self.db.execute("DELETE FROM invites WHERE expires<=?", (now,))
            self.attempts = {k: v for k, v in self.attempts.items() if now - v < 10}
            rows = self.db.execute(
                "SELECT * FROM subs WHERE due<=? ORDER BY due LIMIT 10",
                (now,),
            ).fetchall()
        for row in rows:
            try:
                self.refresh(row["chat"])
            except (Failure, KeyError, ValueError, TypeError, AttributeError):
                self.defer(row, Failure())

    def find_matching_chats(
        self,
        *,
        case_id: str | None = None,
        flight_number: str | None = None,
        phone: str | None = None,
        recipient: str | None = None,
        pnr: str | None = None,
    ) -> list[int]:
        cid = (case_id or "").strip() or None
        flt = (flight_number or "").strip().upper() or None
        pnr_val = (pnr or "").strip().upper() or None
        phone_digits = normalize_phone(phone) if phone else ""
        if len(phone_digits) < 7:
            phone_digits = ""

        rec = (recipient or "").strip()
        if rec:
            lower_rec = rec.lower()
            if lower_rec.startswith("case:") and not cid:
                cid = rec[5:].strip() or None
            elif lower_rec.startswith("flight:") and not flt:
                flt = rec[7:].strip().upper() or None
            elif not phone_digits:
                rec_digits = normalize_phone(rec)
                if len(rec_digits) >= 7:
                    phone_digits = rec_digits

        if not any((cid, flt, phone_digits, pnr_val)):
            return []

        matched: list[int] = []
        seen: set[int] = set()
        with self._db_lock:
            rows = self.db.execute(
                "SELECT chat, cid, flight_number, pnr, phone FROM subs ORDER BY chat"
            ).fetchall()
        for row in rows:
            chat = int(row["chat"])
            if chat in seen:
                continue
            row_cid = (row["cid"] or "").strip()
            row_flt = (row["flight_number"] or "").strip().upper()
            row_pnr = (row["pnr"] or "").strip().upper()
            row_phone = normalize_phone(row["phone"] or "")
            is_match = (
                (cid and row_cid == cid)
                or (flt and row_flt == flt)
                or (phone_digits and len(row_phone) >= 7 and row_phone == phone_digits)
                or (pnr_val and row_pnr == pnr_val)
            )
            if is_match:
                seen.add(chat)
                matched.append(chat)
        return matched

    def notify_event(
        self,
        *,
        case_id: str | None = None,
        flight_number: str | None = None,
        phone: str | None = None,
        recipient: str | None = None,
        body: str | None = None,
        pnr: str | None = None,
        event_type: str | None = None,
    ) -> dict[str, Any]:
        del body, event_type  # Card content is fetched authoritatively from SkyCare backend
        chats = self.find_matching_chats(
            case_id=case_id,
            flight_number=flight_number,
            phone=phone,
            recipient=recipient,
            pnr=pnr,
        )
        notified: list[int] = []
        unchanged: list[int] = []
        removed: list[int] = []
        errors: list[int] = []

        for chat in chats:
            try:
                outcome = self.refresh(chat, force=False)
                if outcome in ("sent", "departed"):
                    notified.append(chat)
                elif outcome == "unchanged":
                    unchanged.append(chat)
                elif outcome in ("removed", "expired"):
                    removed.append(chat)
                else:
                    errors.append(chat)
            except Exception as exc:
                logger.warning("notify_event refresh failed for chat=%s: %s", chat, exc)
                errors.append(chat)

        return {
            "matched": len(chats),
            "notified": notified,
            "unchanged": unchanged,
            "removed": removed,
            "errors": errors,
        }

    def handle(self, update: dict[str, Any]) -> None:
        if not self.tg:
            return
        cb = update.get("callback_query", {})
        msg = cb.get("message") or update.get("message", {})
        chat = msg.get("chat", {})
        if chat.get("type") != "private":
            return
        uid = int(chat["id"])
        if (cb or msg).get("from", {}).get("id") != uid:
            return
        if cb:
            try:
                self.tg.call("answerCallbackQuery", callback_query_id=cb["id"])
            except Failure:
                pass
            text = "/" + cb.get("data", "")
        else:
            text = (msg.get("text") or "").strip()

        parts = text.split(maxsplit=1)
        cmd = parts[0].split("@", 1)[0].lower() if parts else ""
        arg = parts[1].strip() if len(parts) == 2 else ""

        if text.startswith("/"):
            logger.info("Received command %s from chat=%s", cmd if cmd[1:] in COMMANDS else "other", uid)
            if cmd == "/ping":
                self.tg.send(uid, "На связи ✅")
                return
            if cmd == "/help":
                self.tg.send(uid, HELP)
                return

        if self.invite_code and not self._is_chat_authorized(uid):
            if cmd == "/start" and arg and secrets.compare_digest(arg, self.invite_code):
                self._authorize_chat(uid)
                self._send_intro(uid)
                return
            if not text.startswith("/") and text and secrets.compare_digest(text, self.invite_code):
                try:
                    self.tg.call("deleteMessage", chat_id=uid, message_id=msg["message_id"])
                except Failure:
                    pass
                self._authorize_chat(uid)
                self._send_intro(uid)
                return
            if not (cmd == "/start" and arg):
                self.tg.send(
                    uid,
                    "Доступ ограничен. Отправьте /start <код приглашения> или введите код приглашения.",
                )
                return

        if text.startswith("/"):
            if cmd == "/subscribe":
                if not self.booking:
                    self.tg.send(uid, "Откройте персональную ссылку SkyCare. Поиск по брони отключён.")
                    return
                if not arg:
                    self.tg.send(
                        uid,
                        "Отправьте код брони и фамилию одним сообщением. Пример — ABC123 IVANOV.",
                    )
                    return
                text = arg
            elif cmd == "/start":
                if arg and self.invite_code and secrets.compare_digest(arg, self.invite_code):
                    self._authorize_chat(uid)
                    self._send_intro(uid)
                    return
                text = "/start " + arg if arg else "/start"
            elif cmd in ("/status", "/stop"):
                text = cmd
            else:
                self.tg.send(uid, "Неизвестная команда.\n" + HELP)
                return

        if text == "/stop":
            self.stop(uid)
            self.tg.send(uid, "Уведомления отключены. Подписка удалена.")
            return
        if text == "/status":
            self.refresh(uid, force=True)
            return

        if text.startswith("/start ") or (self.booking and text and not text.startswith("/")):
            if not cb and "message_id" in msg:
                try:
                    self.tg.call("deleteMessage", chat_id=uid, message_id=msg["message_id"])
                except Failure:
                    pass
            now = int(time.time())
            with self._db_lock:
                last_attempt = self.attempts.get(uid, 0)
                if now - last_attempt < 10:
                    self.tg.send(uid, "Подождите 10 секунд перед повторной попыткой.")
                    return
                self.attempts[uid] = now

            token: str | None = None
            pnr: str | None = None
            last_name: str | None = None
            is_invite_link = text.startswith("/start ")
            try:
                if is_invite_link:
                    with self._db_lock:
                        row = self.db.execute(
                            "DELETE FROM invites WHERE hash=? AND expires>? RETURNING cid, token",
                            (digest(text[7:].strip()), now),
                        ).fetchone()
                    if not row:
                        if self.invite_code and not self._is_chat_authorized(uid):
                            self.tg.send(
                                uid,
                                "Неверный код приглашения или ссылка истекла. Запросите новую.",
                            )
                        else:
                            self.tg.send(uid, "Ссылка истекла или уже использована. Запросите новую.")
                        return
                    if self.invite_code:
                        self._authorize_chat(uid)
                    token = row["token"]
                    if not self.sky:
                        raise Failure()
                    case = self.sky.refresh(row["cid"], token)
                    if case.get("id") != row["cid"]:
                        raise Failure()
                else:
                    parsed = parse_booking_input(text)
                    if not parsed:
                        self.tg.send(
                            uid,
                            "Введите код брони и фамилию через пробел. Пример — ABC123 IVANOV",
                        )
                        return
                    pnr, last_name = parsed
                    if not self.sky:
                        raise Failure()
                    case = self.sky.subscribe(pnr, last_name)
            except Failure as err:
                code = (
                    err.code
                    if err.code
                    in (
                        "PASSENGER_NOT_IN_DCS",
                        "FLIGHT_NOT_FOUND",
                        "BAD_REQUEST",
                        "UNAUTHORIZED",
                        "FORBIDDEN",
                        "CASE_EXPIRED",
                    )
                    else "OTHER"
                )
                logger.warning("SkyCare subscribe error: status=%s code=%s", err.status, code)
                self.tg.send(uid, subscription_error(err, is_invite_link))
                return

            try:
                self.push(uid, case, token, force=True, pnr=pnr, last_name=last_name)
            except Failure as err:
                if _is_departed_or_closed_error(err):
                    self.stop(uid)
                    self.tg.send(uid, DEPARTED_OR_CLOSED)
                    return
                logger.warning("Failed to push initial case card: status=%s", err.status)
                self.tg.send(uid, "Не удалось получить сводку. Повторите попытку через минуту.")
                return

            if case["flight"].get("status") == "departed":
                return
            self.tg.send(uid, "🔔 Проверка включена. Я напишу при изменениях. Отключить — /stop.")
            return

        self._send_intro(uid)

    def _send_intro(self, uid: int) -> None:
        if not self.tg:
            return
        how = "Откройте персональную ссылку SkyCare и нажмите «Запустить»."
        if self.booking:
            how += (
                "\n\nМожно отправить код брони и фамилию одним сообщением, например ABC123 IVANOV. "
                "Повторный поиск может завершить сеанс в приложении."
            )
        self.tg.send(
            uid,
            INTRO + how + "\nОдин чат отслеживает один рейс. Новая подписка заменяет предыдущую.",
        )

    def prepare_polling(self) -> dict[str, Any]:
        if not self.tg:
            raise Failure(401, "NO_TOKEN")
        profile = self.tg.call("getMe")
        self.bot_username = profile.get("username")
        logger.info("Connected Telegram HelperBot @%s", self.bot_username or "unknown")

        webhook_info = self.tg.call("getWebhookInfo")
        if webhook_info and webhook_info.get("url"):
            logger.warning(
                "Active Telegram webhook detected on startup; calling deleteWebhook(drop_pending_updates=False)"
            )
            self.tg.call("deleteWebhook", drop_pending_updates=False)

        try:
            self.tg.call(
                "setMyCommands",
                commands=[{"command": k, "description": v} for k, v in COMMANDS.items()],
            )
        except Failure as err:
            logger.warning("Failed to update Telegram commands menu: HTTP %s", err.status)

        if profile.get("first_name") != BOT_NAME:
            try:
                self.tg.call("setMyName", name=BOT_NAME)
            except Failure:
                logger.warning("Failed to update Telegram bot name via setMyName")

        self._polling_ready = True
        return profile

    def start_background(self) -> bool:
        if not self.tg:
            return False
        if self._thread and self._thread.is_alive():
            return True
        self._stop_event.clear()
        try:
            self.prepare_polling()
        except Failure as err:
            logger.warning(
                "Telegram prepare_polling failed during startup (HTTP %s); will retry in background",
                err.status or "network",
            )
        self._thread = threading.Thread(
            target=self._run_loop,
            name="skycare-helper-bot",
            daemon=True,
        )
        self._thread.start()
        return True

    def stop_background(self, timeout: float = 5.0) -> None:
        self._stop_event.set()
        thread = self._thread
        if thread and thread.is_alive():
            thread.join(timeout=timeout)
        self._thread = None

    def _run_loop(self) -> None:
        if not self.tg:
            return
        while not self._stop_event.is_set() and not self._polling_ready:
            try:
                self.prepare_polling()
            except Failure as err:
                logger.warning("Telegram startup retry failed (HTTP %s)", err.status or "network")
                self._stop_event.wait(5.0)

        with self._db_lock:
            offset = int(self.db.execute("SELECT offset FROM cursor").fetchone()[0])

        while not self._stop_event.is_set():
            try:
                self.tick()
            except Exception as exc:
                logger.warning("HelperBot tick error: %s", exc)

            try:
                updates = self.tg.call(
                    "getUpdates",
                    offset=offset,
                    timeout=5,
                    allowed_updates=["message", "callback_query"],
                )
            except Failure as err:
                if err.status == 409:
                    logger.warning(
                        "Telegram getUpdates returned 409 conflict; checking webhook and backing off"
                    )
                    try:
                        if self.tg.call("getWebhookInfo").get("url"):
                            self.tg.call("deleteWebhook", drop_pending_updates=False)
                    except Failure:
                        pass
                    self._stop_event.wait(5.0)
                    continue
                if err.status == 401:
                    logger.error("Telegram getUpdates returned 401 Unauthorized; stopping polling loop")
                    break
                logger.warning("Telegram getUpdates failed (HTTP %s)", err.status or "network")
                self._stop_event.wait(max(5, err.retry))
                continue

            for update in updates:
                if self._stop_event.is_set():
                    break
                try:
                    self.handle(update)
                except (Failure, KeyError, ValueError, TypeError, AttributeError, sqlite3.Error) as err:
                    logger.warning("HelperBot update handling error: %s %s", type(err).__name__, getattr(err, "status", ""))
                    msg = update.get("message") or update.get("callback_query", {}).get("message", {})
                    chat = msg.get("chat", {})
                    if chat.get("type") == "private":
                        self._safe_send(int(chat["id"]), "Не удалось обработать запрос. Попробуйте /help.")
                offset = int(update["update_id"]) + 1
                with self._db_lock:
                    self.db.execute("UPDATE cursor SET offset=? WHERE id=1", (offset,))


Bot = HelperBot
