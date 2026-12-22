from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from typing import Any

from pydantic import AliasChoices, BaseModel, ConfigDict, Field


class NotificationMessage(BaseModel):
    """Notification payload compatible with SkyCare backend (snake_case or camelCase)."""

    model_config = ConfigDict(extra="allow", populate_by_name=True)

    channel: str | None = None
    recipient: str | None = None
    phone: str | None = None
    pnr: str | None = None
    case_id: str | None = Field(
        default=None,
        validation_alias=AliasChoices("case_id", "caseId"),
    )
    flight_id: str | None = Field(
        default=None,
        validation_alias=AliasChoices("flight_id", "flightId"),
    )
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
    title: str | None = Field(
        default=None,
        validation_alias=AliasChoices("title", "subject"),
    )
    text: str | None = Field(
        default=None,
        validation_alias=AliasChoices("text", "body", "message"),
    )
    metadata: dict[str, Any] = Field(default_factory=dict)

    def resolved_case_id(self) -> str | None:
        for candidate in (
            self.case_id,
            self.metadata.get("case_id"),
            self.metadata.get("caseId"),
        ):
            if isinstance(candidate, str) and candidate.strip():
                return candidate.strip()
        if isinstance(self.recipient, str) and self.recipient.strip().lower().startswith("case:"):
            val = self.recipient.strip()[5:].strip()
            if val:
                return val
        return None

    def resolved_flight_number(self) -> str | None:
        for candidate in (
            self.flight_number,
            self.metadata.get("flight_number"),
            self.metadata.get("flightNumber"),
        ):
            if isinstance(candidate, str) and candidate.strip():
                return candidate.strip().upper()
        if isinstance(self.recipient, str) and self.recipient.strip().lower().startswith("flight:"):
            val = self.recipient.strip()[7:].strip().upper()
            if val:
                return val
        return None

    def resolved_pnr(self) -> str | None:
        for candidate in (self.pnr, self.metadata.get("pnr"), self.metadata.get("PNR")):
            if isinstance(candidate, str) and candidate.strip():
                return candidate.strip().upper()
        return None

    def resolved_phone(self) -> str | None:
        for candidate in (self.phone, self.metadata.get("phone"), self.recipient):
            if isinstance(candidate, str) and candidate.strip():
                stripped = candidate.strip()
                if not stripped.lower().startswith(("case:", "flight:")):
                    return stripped
        return None

    def resolved_event_type(self) -> str | None:
        for candidate in (
            self.event_type,
            self.metadata.get("event_type"),
            self.metadata.get("eventType"),
        ):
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
        flight_number = self.resolved_flight_number()
        if flight_number:
            flight = flight_number
            if self.flight_date:
                flight = f"{flight} ({self.flight_date})"
            meta_bits.append(f"Рейс: {flight}")
        pnr = self.resolved_pnr()
        if pnr:
            meta_bits.append(f"PNR: {pnr}")
        event_type = self.resolved_event_type()
        if event_type:
            meta_bits.append(f"Событие: {event_type}")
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
