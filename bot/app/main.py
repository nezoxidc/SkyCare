from __future__ import annotations

import logging
from collections import deque
from datetime import datetime, timezone
from typing import Any

from fastapi import FastAPI

from app.channels import BotChannel, MaxBotChannel, NotificationMessage, TelegramChannel
from app.config import Settings, load_settings
from app.subscribers import SubscriberStore, normalize_key

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s: %(message)s",
)
logger = logging.getLogger("skycare.bot")

settings: Settings = load_settings()
subscribers = SubscriberStore(settings.subscribers_file or None)

telegram_channel = TelegramChannel(
    bot_token=settings.telegram_bot_token,
    default_chat_id=settings.telegram_default_chat_id,
    subscribers=subscribers,
    timeout_seconds=settings.http_timeout_seconds,
)
max_channel = MaxBotChannel(
    bot_token=settings.max_bot_token,
    api_url=settings.max_api_url,
    subscribers=subscribers,
    timeout_seconds=settings.http_timeout_seconds,
)

channels: list[BotChannel] = [telegram_channel, max_channel]
notification_logs: deque[dict[str, Any]] = deque(maxlen=200)

app = FastAPI(
    title="SkyCare Bot Gateway",
    description="Лёгкий шлюз уведомлений для Telegram, MAX и подключаемых бот-каналов.",
    version="0.1.0",
)


def _utc_now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


@app.get("/health", summary="Проверка состояния сервиса")
def health() -> dict[str, Any]:
    return {
        "status": "ok",
        "service": "skycare-bot",
        "backend_url": settings.skycare_backend_url,
        "subscribers": subscribers.stats(),
        "channels": {ch.name: ch.is_configured() for ch in channels},
    }


@app.get("/channels", summary="Список каналов и статус настройки")
def list_channels() -> dict[str, Any]:
    return {
        "channels": [
            {
                "name": ch.name,
                "configured": ch.is_configured(),
                "mode": "active" if ch.is_configured() else "standby",
            }
            for ch in channels
        ]
    }


@app.post("/webhook/notify", summary="Приём уведомления от SkyCare backend")
async def webhook_notify(payload: NotificationMessage) -> dict[str, Any]:
    results = []
    for ch in channels:
        result = await ch.send(payload)
        results.append(result.to_dict())

    entry = {
        "received_at": _utc_now(),
        "payload": payload.model_dump(mode="json", exclude_none=True),
        "results": results,
    }
    notification_logs.appendleft(entry)
    logger.info(
        "notify event=%s flight=%s results=%s",
        payload.event_type,
        payload.flight_number,
        [(r["channel"], r["status"]) for r in results],
    )
    return {"status": "accepted", **entry}


@app.post("/webhook/telegram", summary="Webhook обновлений Telegram Bot API")
async def webhook_telegram(update: dict[str, Any]) -> dict[str, Any]:
    message = update.get("message") or update.get("edited_message") or {}
    chat = message.get("chat") or {}
    chat_id = chat.get("id")
    text = str(message.get("text") or "").strip()
    sender = message.get("from") or {}
    username = sender.get("username")

    if chat_id is None or not text:
        return {"ok": True, "action": "ignored"}

    if text.startswith("/start"):
        parts = text.split(maxsplit=1)
        if len(parts) < 2:
            if telegram_channel.is_configured():
                await telegram_channel.send_text(
                    str(chat_id),
                    "Добро пожаловать в SkyCare! Отправьте /start <PNR> или /start <телефон>, "
                    "чтобы получать уведомления о задержке рейса и услугах.",
                )
            return {"ok": True, "action": "help_prompt"}

        parsed = normalize_key(parts[1])
        if not parsed:
            if telegram_channel.is_configured():
                await telegram_channel.send_text(
                    str(chat_id),
                    "Не удалось распознать PNR или телефон. Пример: /start C5LC6S или /start +79991234567",
                )
            return {"ok": True, "action": "invalid_key"}

        key_type, key_value = parsed
        record = subscribers.subscribe(
            key_type=key_type,
            key_value=key_value,
            channel="telegram",
            chat_id=str(chat_id),
            username=username,
        )
        if telegram_channel.is_configured():
            await telegram_channel.send_text(
                str(chat_id),
                f"Готово! Подписка SkyCare оформлена для {key_type.upper()}: {key_value}.",
            )
        return {"ok": True, "action": "subscribed", "subscriber": record}

    return {"ok": True, "action": "ignored"}


@app.post("/webhook/max", summary="Webhook обновлений MAX (заготовка)")
async def webhook_max(update: dict[str, Any]) -> dict[str, Any]:
    message = update.get("message") or update
    chat_id = message.get("chat_id") or (message.get("chat") or {}).get("id")
    text = str(message.get("text") or "").strip()

    if chat_id is not None and text.startswith("/start"):
        parts = text.split(maxsplit=1)
        if len(parts) >= 2:
            parsed = normalize_key(parts[1])
            if parsed:
                key_type, key_value = parsed
                record = subscribers.subscribe(
                    key_type=key_type,
                    key_value=key_value,
                    channel="max",
                    chat_id=str(chat_id),
                )
                return {"ok": True, "action": "subscribed", "subscriber": record}

    logger.info("[max:webhook] received update keys=%s", sorted(update.keys()))
    return {"ok": True, "action": "logged"}


@app.get("/logs", summary="Последние полученные уведомления")
def list_logs(limit: int = 50) -> dict[str, Any]:
    safe_limit = max(1, min(limit, 200))
    items = list(notification_logs)[:safe_limit]
    return {"count": len(items), "items": items}
