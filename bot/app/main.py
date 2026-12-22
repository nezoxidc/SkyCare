from __future__ import annotations

import asyncio
from collections import deque
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
import logging
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from fastapi import FastAPI

from app.channels import BotChannel, MaxBotChannel, NotificationMessage, TelegramChannel
from app.config import Settings, load_settings
from app.helper_bot import (
    HelperBot,
    SkyCareClient,
    TelegramClient,
    is_valid_bot_token,
    validate_base_url,
)
from app.subscribers import SubscriberStore, normalize_key

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s: %(message)s",
)
logger = logging.getLogger("skycare.bot")

try:
    MOSCOW_TZ = ZoneInfo("Europe/Moscow")
except ZoneInfoNotFoundError:
    MOSCOW_TZ = timezone(timedelta(hours=3))


def _msk_now() -> str:
    return datetime.now(MOSCOW_TZ).isoformat(timespec="seconds")


def _build_helper_bot(cfg: Settings) -> HelperBot | None:
    if not cfg.telegram_bot_token:
        logger.info("TELEGRAM_BOT_TOKEN is unset; SkyCareHelper starting in standby mode.")
        return None
    if not is_valid_bot_token(cfg.telegram_bot_token):
        logger.error("TELEGRAM_BOT_TOKEN has invalid format; SkyCareHelper staying in standby mode.")
        return None
    try:
        validated_url = validate_base_url(
            cfg.skycare_backend_url,
            allow_demo_http=cfg.allow_demo_http,
        )
    except ValueError as exc:
        logger.error("Invalid SKYCARE_URL for HelperBot (%s); staying in standby mode.", exc)
        return None

    tg = TelegramClient(cfg.telegram_bot_token)
    sky = SkyCareClient(
        validated_url,
        cfg.terminal_login,
        cfg.terminal_password,
        allow_demo_http=cfg.allow_demo_http,
        timeout=min(cfg.http_timeout_seconds, 12.0),
    )
    return HelperBot(
        path=cfg.skycare_db,
        tg=tg,
        sky=sky,
        interval=cfg.check_seconds,
        booking=bool(cfg.terminal_password),
        invite_code=cfg.invite_code,
    )


def create_app(
    custom_settings: Settings | None = None,
    *,
    helper_bot: HelperBot | None = None,
    start_helper_polling: bool = True,
) -> FastAPI:
    cfg = custom_settings or load_settings()
    sub_store = SubscriberStore(cfg.subscribers_file or None)

    tg_channel = TelegramChannel(
        bot_token=cfg.telegram_bot_token,
        default_chat_id=cfg.telegram_default_chat_id,
        subscribers=sub_store,
        timeout_seconds=cfg.http_timeout_seconds,
    )
    mx_channel = MaxBotChannel(
        bot_token=cfg.max_bot_token,
        api_url=cfg.max_api_url,
        subscribers=sub_store,
        timeout_seconds=cfg.http_timeout_seconds,
    )
    ch_list: list[BotChannel] = [tg_channel, mx_channel]
    logs: deque[dict[str, Any]] = deque(maxlen=200)

    @asynccontextmanager
    async def lifespan(application: FastAPI):
        owned_bot = False
        active_bot: HelperBot | None = getattr(application.state, "helper_bot", None)
        if active_bot is None:
            active_bot = _build_helper_bot(cfg)
            application.state.helper_bot = active_bot
            owned_bot = active_bot is not None

        if active_bot is not None and start_helper_polling:
            active_bot.start_background()
        try:
            yield
        finally:
            if active_bot is not None and start_helper_polling:
                active_bot.stop_background()
            if owned_bot and active_bot is not None:
                active_bot.close()

    application = FastAPI(
        title="SkyCare Bot Gateway",
        description="Шлюз уведомлений и интерактивный Telegram-бот SkyCareHelper (Telegram, MAX).",
        version="0.2.0",
        lifespan=lifespan,
    )

    application.state.settings = cfg
    application.state.subscribers = sub_store
    application.state.telegram_channel = tg_channel
    application.state.max_channel = mx_channel
    application.state.channels = ch_list
    application.state.notification_logs = logs
    application.state.helper_bot = helper_bot

    @application.get("/health", summary="Проверка состояния сервиса")
    def health() -> dict[str, Any]:
        bot: HelperBot | None = getattr(application.state, "helper_bot", None)
        helper_active = bool(bot is not None and (bot.is_running or bot.tg is not None))
        return {
            "status": "ok",
            "service": "skycare-bot",
            "backend_url": cfg.skycare_backend_url,
            "subscribers": sub_store.stats(),
            "channels": {ch.name: ch.is_configured() for ch in ch_list},
            "helper_bot_active": helper_active,
            "bot_username": bot.bot_username if bot is not None else None,
            "subscribers_count": bot.subscribers_count() if bot is not None else 0,
        }

    @application.get("/channels", summary="Список каналов и статус настройки")
    def list_channels() -> dict[str, Any]:
        return {
            "channels": [
                {
                    "name": ch.name,
                    "configured": ch.is_configured(),
                    "mode": "active" if ch.is_configured() else "standby",
                }
                for ch in ch_list
            ]
        }

    @application.post("/webhook/notify", summary="Приём уведомления от SkyCare backend")
    async def webhook_notify(payload: NotificationMessage) -> dict[str, Any]:
        results: list[dict[str, Any]] = []
        helper_summary: dict[str, Any] | None = None
        helper_notified_ids: set[str] = set()

        bot: HelperBot | None = getattr(application.state, "helper_bot", None)
        if bot is not None:
            try:
                helper_summary = await asyncio.wait_for(
                    asyncio.to_thread(
                        bot.notify_event,
                        case_id=payload.resolved_case_id(),
                        flight_number=payload.resolved_flight_number(),
                        phone=payload.resolved_phone(),
                        recipient=payload.recipient,
                        body=payload.text,
                        pnr=payload.resolved_pnr(),
                        event_type=payload.resolved_event_type(),
                    ),
                    timeout=5.0,
                )
                helper_notified_ids = {str(cid) for cid in helper_summary.get("notified", [])}
                results.append(
                    {
                        "channel": "telegram_helper",
                        "status": "sent" if helper_notified_ids else "ok",
                        "detail": (
                            f"matched={helper_summary['matched']}, "
                            f"notified={len(helper_notified_ids)}, "
                            f"unchanged={len(helper_summary['unchanged'])}, "
                            f"removed={len(helper_summary['removed'])}"
                        ),
                        "targets": sorted(helper_notified_ids),
                    }
                )
            except Exception as exc:
                logger.warning("helper_bot.notify_event failed: %s", exc)
                results.append(
                    {
                        "channel": "telegram_helper",
                        "status": "error",
                        "detail": str(exc),
                        "targets": [],
                    }
                )

        for ch in ch_list:
            if ch.name == "telegram" and helper_notified_ids:
                # Avoid duplicate plain-text delivery to chats already updated with rich SkyCare cards,
                # while preserving TELEGRAM_DEFAULT_CHAT_ID fallback for distinct ops/demo chats.
                legacy_targets = tg_channel._resolve_targets(payload)
                remaining = [cid for cid in legacy_targets if cid not in helper_notified_ids]
                if not remaining:
                    results.append(
                        {
                            "channel": ch.name,
                            "status": "sent",
                            "detail": "Доставлено через SkyCareHelper",
                            "targets": sorted(helper_notified_ids),
                        }
                    )
                    continue
            result = await ch.send(payload)
            results.append(result.to_dict())

        entry: dict[str, Any] = {
            "received_at": _msk_now(),
            "payload": payload.model_dump(mode="json", exclude_none=True),
            "results": results,
        }
        if helper_summary is not None:
            entry["helper_bot"] = helper_summary

        logs.appendleft(entry)
        logger.info(
            "notify event=%s flight=%s case=%s results=%s",
            payload.resolved_event_type(),
            payload.resolved_flight_number(),
            payload.resolved_case_id(),
            [(r["channel"], r["status"]) for r in results],
        )
        return {"status": "accepted", **entry}

    @application.post("/webhook/telegram", summary="Webhook обновлений Telegram Bot API")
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
                if tg_channel.is_configured():
                    await tg_channel.send_text(
                        str(chat_id),
                        "Добро пожаловать в SkyCare! Отправьте /start <PNR> или /start <телефон>, "
                        "чтобы получать уведомления о задержке рейса и услугах.",
                    )
                return {"ok": True, "action": "help_prompt"}

            parsed = normalize_key(parts[1])
            if not parsed:
                if tg_channel.is_configured():
                    await tg_channel.send_text(
                        str(chat_id),
                        "Не удалось распознать PNR или телефон. Пример: /start C5LC6S или /start +79991234567",
                    )
                return {"ok": True, "action": "invalid_key"}

            key_type, key_value = parsed
            record = sub_store.subscribe(
                key_type=key_type,
                key_value=key_value,
                channel="telegram",
                chat_id=str(chat_id),
                username=username,
            )
            if tg_channel.is_configured():
                await tg_channel.send_text(
                    str(chat_id),
                    f"Готово! Подписка SkyCare оформлена для {key_type.upper()}: {key_value}.",
                )
            return {"ok": True, "action": "subscribed", "subscriber": record}

        return {"ok": True, "action": "ignored"}

    @application.post("/webhook/max", summary="Webhook обновлений MAX (заготовка)")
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
                    record = sub_store.subscribe(
                        key_type=key_type,
                        key_value=key_value,
                        channel="max",
                        chat_id=str(chat_id),
                    )
                    return {"ok": True, "action": "subscribed", "subscriber": record}

        logger.info("[max:webhook] received update keys=%s", sorted(update.keys()))
        return {"ok": True, "action": "logged"}

    @application.get("/logs", summary="Последние полученные уведомления")
    def list_logs(limit: int = 50) -> dict[str, Any]:
        safe_limit = max(1, min(limit, 200))
        items = list(logs)[:safe_limit]
        return {"count": len(items), "items": items}

    return application


app = create_app()
settings: Settings = app.state.settings
subscribers: SubscriberStore = app.state.subscribers
telegram_channel: TelegramChannel = app.state.telegram_channel
max_channel: MaxBotChannel = app.state.max_channel
channels: list[BotChannel] = app.state.channels
notification_logs: deque[dict[str, Any]] = app.state.notification_logs
