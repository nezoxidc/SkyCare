from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from typing import Any

from pydantic import AliasChoices, BaseModel, ConfigDict, Field


class NotificationMessage(BaseModel):
    """Notification payload compatible with SkyCare backend (snake_case or camelCase)."""

    model_config = ConfigDict(extra="allow", populate_by_name=True)

    recipient: str | None = None
    phone: str | None = None
    pnr: str | None = None
    flight_number: str | None = Field(
        default=None,
        validation_alias=AliasChoices("flight_number", "flightNumber"),
    )
    flight_date: str | None = Field(
        default=None,
        validation_alias=AliasChoices("flight_date", "flightDate"),
    )
    event_type: str | None = Field(
        default=None,
        validation_alias=AliasChoices("event_type", "eventType"),
    )
    title: str | None = None
    text: str | None = Field(
        default=None,
        validation_alias=AliasChoices("text", "message"),
    )
    metadata: dict[str, Any] = Field(default_factory=dict)

    def resolved_pnr(self) -> str | None:
        if self.pnr and self.pnr.strip():
            return self.pnr.strip().upper()
        meta_pnr = self.metadata.get("pnr")
        if isinstance(meta_pnr, str) and meta_pnr.strip():
            return meta_pnr.strip().upper()
        return None

    def resolved_phone(self) -> str | None:
        for candidate in (self.phone, self.recipient, self.metadata.get("phone")):
            if isinstance(candidate, str) and candidate.strip():
                return candidate.strip()
        return None

    def format_text(self) -> str:
        parts: list[str] = []
        if self.title and self.title.strip():
            parts.append(self.title.strip())
        if self.text and self.text.strip():
            parts.append(self.text.strip())
        meta_bits: list[str] = []
        if self.flight_number:
            flight = self.flight_number
            if self.flight_date:
                flight = f"{flight} ({self.flight_date})"
            meta_bits.append(f"Рейс: {flight}")
        pnr = self.resolved_pnr()
        if pnr:
            meta_bits.append(f"PNR: {pnr}")
        if self.event_type:
            meta_bits.append(f"Событие: {self.event_type}")
        if meta_bits:
            parts.append(" | ".join(meta_bits))
        return "\n".join(parts) if parts else "Уведомление от SkyCare"


@dataclass
class ChannelSendResult:
    channel: str
    status: str  # "sent" | "standby" | "error"
    detail: str
    targets: list[str] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return {
            "channel": self.channel,
            "status": self.status,
            "detail": self.detail,
            "targets": list(self.targets),
        }


class BotChannel(ABC):
    """Base contract for pluggable messaging bot channels."""

    name: str

    @abstractmethod
    def is_configured(self) -> bool:
        """Return True when the channel has the credentials required to deliver messages."""

    @abstractmethod
    async def send(self, message: NotificationMessage) -> ChannelSendResult:
        """Deliver notification or log cleanly in standby mode when unconfigured."""
