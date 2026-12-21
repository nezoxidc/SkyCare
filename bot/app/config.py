from __future__ import annotations

import os
from dataclasses import dataclass


@dataclass(frozen=True)
class Settings:
    telegram_bot_token: str
    telegram_default_chat_id: str
    max_bot_token: str
    max_api_url: str
    skycare_backend_url: str
    subscribers_file: str
    http_timeout_seconds: float = 10.0

    @classmethod
    def from_env(cls) -> Settings:
        return cls(
            telegram_bot_token=os.getenv("TELEGRAM_BOT_TOKEN", "").strip(),
            telegram_default_chat_id=os.getenv("TELEGRAM_DEFAULT_CHAT_ID", "").strip(),
            max_bot_token=os.getenv("MAX_BOT_TOKEN", "").strip(),
            max_api_url=os.getenv("MAX_API_URL", "").strip().rstrip("/"),
            skycare_backend_url=os.getenv("SKYCARE_BACKEND_URL", "http://backend:8080").strip().rstrip("/"),
            subscribers_file=os.getenv("SUBSCRIBERS_FILE", "").strip(),
            http_timeout_seconds=float(os.getenv("BOT_HTTP_TIMEOUT_SECONDS", "10")),
        )


def load_settings() -> Settings:
    return Settings.from_env()
