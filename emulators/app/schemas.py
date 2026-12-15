from __future__ import annotations

import datetime as dt
from typing import Any, Optional

from pydantic import BaseModel, Field


class RequestLogEntry(BaseModel):
    id: int
    timestamp: dt.datetime
    system: str  # "dcs" | "hotels" | "transfers" | "baggage" | "notifications"
    method: str
    path: str
    status_code: int
    duration_ms: float
    request_body: Optional[Any] = None
    response_body: Optional[Any] = None


class EmulatorError(BaseModel):
    code: str
    message: str
    details: dict[str, Any] = Field(default_factory=dict)
