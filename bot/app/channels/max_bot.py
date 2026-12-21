from __future__ import annotations

import logging

import httpx

from app.channels.base import BotChannel, ChannelSendResult, NotificationMessage
from app.subscribers import SubscriberStore

logger = logging.getLogger("skycare.bot.max")


class MaxBotChannel(BotChannel):
    """Adapter for MAX Bot API (works in standby mode until credentials are set)."""

    name = "max"

    def __init__(
        self,
        bot_token: str,
        api_url: str,
        subscribers: SubscriberStore,
        timeout_seconds: float = 10.0,
    ) -> None:
        self._bot_token = bot_token.strip()
        self._api_url = api_url.strip().rstrip("/")
        self._subscribers = subscribers
        self._timeout = timeout_seconds

    def is_configured(self) -> bool:
        return bool(self._bot_token and self._api_url)

    async def send(self, message: NotificationMessage) -> ChannelSendResult:
        text = message.format_text()
        targets = self._subscribers.find_chat_ids(
            channel=self.name,
            pnr=message.resolved_pnr(),
            phone=message.resolved_phone(),
        )

        if not self.is_configured():
            logger.info("[max:standby] targets=%s text=%s", targets or ["<none>"], text)
            return ChannelSendResult(
                channel=self.name,
                status="standby",
                detail="MAX_BOT_TOKEN или MAX_API_URL не заданы — уведомление записано в журнал",
                targets=targets,
            )

        if not targets:
            logger.info("[max:standby] no subscriber chat_id for text=%s", text)
            return ChannelSendResult(
                channel=self.name,
                status="standby",
                detail="Нет подписчика MAX для указанного PNR/телефона",
                targets=[],
            )

        headers = {"Authorization": f"Bearer {self._bot_token}"}
        endpoint = f"{self._api_url}/messages"
        delivered: list[str] = []
        errors: list[str] = []

        async with httpx.AsyncClient(timeout=self._timeout) as client:
            for chat_id in targets:
                try:
                    resp = await client.post(
                        endpoint,
                        headers=headers,
                        json={
                            "chat_id": chat_id,
                            "text": text,
                            "metadata": message.metadata,
                        },
                    )
                    if resp.is_success:
                        delivered.append(chat_id)
                    else:
                        errors.append(f"{chat_id}: HTTP {resp.status_code}")
                except Exception as exc:
                    logger.warning("[max:error] chat_id=%s err=%s", chat_id, exc)
                    errors.append(f"{chat_id}: {exc}")

        if delivered:
            return ChannelSendResult(
                channel=self.name,
                status="sent",
                detail=f"Доставлено: {len(delivered)}, ошибок: {len(errors)}",
                targets=delivered,
            )
        return ChannelSendResult(
            channel=self.name,
            status="error",
            detail="; ".join(errors) or "Не удалось отправить в MAX",
            targets=targets,
        )
