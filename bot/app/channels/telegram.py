from __future__ import annotations

import logging

import httpx

from app.channels.base import BotChannel, ChannelSendResult, NotificationMessage
from app.subscribers import SubscriberStore

logger = logging.getLogger("skycare.bot.telegram")


class TelegramChannel(BotChannel):
    name = "telegram"

    def __init__(
        self,
        bot_token: str,
        default_chat_id: str,
        subscribers: SubscriberStore,
        timeout_seconds: float = 10.0,
    ) -> None:
        self._bot_token = bot_token.strip()
        self._default_chat_id = default_chat_id.strip()
        self._subscribers = subscribers
        self._timeout = timeout_seconds

    def is_configured(self) -> bool:
        return bool(self._bot_token)

    def _resolve_targets(self, message: NotificationMessage) -> list[str]:
        chat_ids = self._subscribers.find_chat_ids(
            channel=self.name,
            pnr=message.resolved_pnr(),
            phone=message.resolved_phone(),
        )
        if not chat_ids and self._default_chat_id:
            chat_ids = [self._default_chat_id]
        return chat_ids

    async def send_text(self, chat_id: str, text: str) -> tuple[bool, str]:
        if not self.is_configured():
            logger.info("[telegram:standby] chat_id=%s text=%s", chat_id, text)
            return False, "standby"
        url = f"https://api.telegram.org/bot{self._bot_token}/sendMessage"
        payload = {"chat_id": chat_id, "text": text}
        async with httpx.AsyncClient(timeout=self._timeout) as client:
            resp = await client.post(url, json=payload)
        if resp.is_success:
            return True, f"HTTP {resp.status_code}"
        return False, f"HTTP {resp.status_code}: {resp.text[:200]}"

    async def send(self, message: NotificationMessage) -> ChannelSendResult:
        text = message.format_text()
        targets = self._resolve_targets(message)

        if not self.is_configured():
            logger.info("[telegram:standby] targets=%s text=%s", targets or ["<none>"], text)
            return ChannelSendResult(
                channel=self.name,
                status="standby",
                detail="TELEGRAM_BOT_TOKEN не задан — уведомление записано в журнал",
                targets=targets,
            )

        if not targets:
            logger.info("[telegram:standby] no subscriber or default chat_id for text=%s", text)
            return ChannelSendResult(
                channel=self.name,
                status="standby",
                detail="Нет подходящего подписчика и не задан TELEGRAM_DEFAULT_CHAT_ID",
                targets=[],
            )

        delivered: list[str] = []
        errors: list[str] = []
        for chat_id in targets:
            try:
                ok, detail = await self.send_text(chat_id, text)
                if ok:
                    delivered.append(chat_id)
                else:
                    errors.append(f"{chat_id}: {detail}")
            except Exception as exc:
                logger.warning("[telegram:error] chat_id=%s err=%s", chat_id, exc)
                errors.append(f"{chat_id}: {exc}")

        if delivered and not errors:
            return ChannelSendResult(
                channel=self.name,
                status="sent",
                detail=f"Отправлено в {len(delivered)} чат(ов)",
                targets=delivered,
            )
        if delivered and errors:
            return ChannelSendResult(
                channel=self.name,
                status="sent",
                detail=f"Доставлено: {len(delivered)}, ошибок: {len(errors)} ({'; '.join(errors)})",
                targets=delivered,
            )
        return ChannelSendResult(
            channel=self.name,
            status="error",
            detail="; ".join(errors) or "Не удалось отправить в Telegram",
            targets=targets,
        )
