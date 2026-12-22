from __future__ import annotations

import os
from dataclasses import dataclass


def _parse_int(value: str | None, default: int, minimum: int = 1) -> int:
    try:
        parsed = int((value or "").strip())
    except ValueError:
        return default
    return max(minimum, parsed)


def _parse_float(value: str | None, default: float, minimum: float = 0.5) -> float:
    try:
        parsed = float((value or "").strip())
    except ValueError:
        return default
    return max(minimum, parsed)


@dataclass(frozen=True)
class Settings:
    telegram_bot_token: str
    telegram_default_chat_id: str
    max_bot_token: str
    max_api_url: str
    skycare_backend_url: str
    subscribers_file: str
    skycare_db: str = "/app/data/skycare.sqlite3"
    allow_demo_http: bool = False
    check_seconds: int = 60
    terminal_login: str = "terminal"
    terminal_password: str = "demo"
    invite_code: str = ""
    http_timeout_seconds: float = 10.0

    @classmethod
    def from_env(cls) -> Settings:
        token = (os.getenv("TELEGRAM_BOT_TOKEN") or os.getenv("TG_BOT_TOKEN") or "").strip()
        backend_url = (
            os.getenv("SKYCARE_URL")
            or os.getenv("SKYCARE_BACKEND_URL")
            or "http://backend:8080"
        ).strip().rstrip("/")
        terminal_login = (
            os.getenv("SKYCARE_TERMINAL_LOGIN")
            or os.getenv("SKYCARE_LOGIN")
            or "terminal"
        ).strip()
        terminal_password = (
            os.getenv("SKYCARE_TERMINAL_PASSWORD")
            or os.getenv("SKYCARE_PASSWORD")
            or "demo"
        ).strip()
        invite_code = (
            os.getenv("INVITE_CODE")
            or os.getenv("BOT_INVITE_CODE")
            or ""
        ).strip()
        return cls(
            telegram_bot_token=token,
            telegram_default_chat_id=os.getenv("TELEGRAM_DEFAULT_CHAT_ID", "").strip(),
            max_bot_token=os.getenv("MAX_BOT_TOKEN", "").strip(),
            max_api_url=os.getenv("MAX_API_URL", "").strip().rstrip("/"),
            skycare_backend_url=backend_url,
            subscribers_file=os.getenv("SUBSCRIBERS_FILE", "").strip(),
            skycare_db=(os.getenv("SKYCARE_DB") or "/app/data/skycare.sqlite3").strip(),
            allow_demo_http=os.getenv("ALLOW_DEMO_HTTP", "0").strip() == "1",
            check_seconds=_parse_int(os.getenv("CHECK_SECONDS"), default=60, minimum=15),
            terminal_login=terminal_login,
            terminal_password=terminal_password,
            invite_code=invite_code,
            http_timeout_seconds=_parse_float(os.getenv("BOT_HTTP_TIMEOUT_SECONDS"), default=10.0),
        )


def load_settings() -> Settings:
    return Settings.from_env()
