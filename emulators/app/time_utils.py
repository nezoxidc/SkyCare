from __future__ import annotations

from datetime import date, datetime, timedelta, timezone, tzinfo

try:
    from zoneinfo import ZoneInfo

    MOSCOW_TZ: tzinfo = ZoneInfo("Europe/Moscow")
except Exception:  # pragma: no cover - fallback when tzdata is unavailable (e.g. Windows)
    MOSCOW_TZ = timezone(timedelta(hours=3), name="MSK")


def now_msk() -> datetime:
    """Return current timezone-aware datetime in Moscow Time (Europe/Moscow, UTC+3)."""
    return datetime.now(MOSCOW_TZ).replace(microsecond=0)


def now_msk_naive() -> datetime:
    """Return current Moscow wall-clock datetime without tzinfo (for LocalDateTime wire compatibility)."""
    return now_msk().replace(tzinfo=None)


def today_msk() -> date:
    """Return current calendar date in Moscow Time."""
    return now_msk().date()


def parse_msk_naive(value: str) -> datetime:
    """Parse an ISO-8601 datetime string into naive Moscow wall-clock datetime."""
    raw = value.strip()
    if raw.endswith("Z"):
        raw = raw[:-1] + "+00:00"
    dt = datetime.fromisoformat(raw)
    if dt.tzinfo is not None:
        return dt.astimezone(MOSCOW_TZ).replace(tzinfo=None)
    return dt
