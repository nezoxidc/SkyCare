from __future__ import annotations

from typing import Literal

from fastapi import APIRouter
from pydantic import BaseModel, Field

from app.store import DomainError
from app.time_utils import now_msk_naive

router = APIRouter(prefix="/api/notifications", tags=["Шлюз SMS / push"])


class SendNotificationRequest(BaseModel):
    channel: Literal["sms", "push"] = "sms"
    recipient: str = Field(..., min_length=1, examples=["+79991234567"])
    message: str = Field(..., min_length=1, examples=["Ваш рейс S71042 задержан. Оформите отель и трансфер в SkyCare."])
    flight_number: str | None = None
    case_id: str | None = None


class NotificationSettingsRequest(BaseModel):
    simulate_unavailable: bool = False


class _NotificationStore:
    def __init__(self) -> None:
        self.items: list[dict] = []
        self.simulate_unavailable: bool = False
        self._seq: int = 0

    def reset(self) -> None:
        self.items.clear()
        self.simulate_unavailable = False
        self._seq = 0


notif_store = _NotificationStore()


@router.get("", summary="Список отправленных SMS / push уведомлений")
def list_notifications() -> dict:
    return {
        "simulate_unavailable": notif_store.simulate_unavailable,
        "count": len(notif_store.items),
        "items": notif_store.items,
    }


@router.post("/send", summary="Отправить уведомление пассажиру (SMS / push)")
def send_notification(req: SendNotificationRequest) -> dict:
    if notif_store.simulate_unavailable:
        raise DomainError(503, "SMS_GATEWAY_UNAVAILABLE", "Шлюз SMS/push временно недоступен (симуляция 503)")
    notif_store._seq += 1
    entry = {
        "id": f"NTF-{notif_store._seq:04d}",
        "channel": req.channel,
        "recipient": req.recipient,
        "message": req.message,
        "flight_number": req.flight_number,
        "case_id": req.case_id,
        "status": "delivered",
        "sent_at": now_msk_naive().isoformat(timespec="seconds"),
    }
    notif_store.items.insert(0, entry)
    if len(notif_store.items) > 100:
        notif_store.items.pop()
    return entry


@router.put("/settings", summary="Настройки симуляции сбоя шлюза уведомлений")
def update_settings(req: NotificationSettingsRequest) -> dict:
    notif_store.simulate_unavailable = req.simulate_unavailable
    return {"simulate_unavailable": notif_store.simulate_unavailable}
