from __future__ import annotations

import datetime as dt
from enum import Enum
from typing import Any, Optional

from pydantic import BaseModel, Field


# =============================================================================
# 1. Airport Board / Airline System Emulator
# =============================================================================

class FlightStatus(str, Enum):
    SCHEDULED = "scheduled"
    DELAYED = "delayed"
    CANCELLED = "cancelled"


class DelayReasonCode(str, Enum):
    WEATHER = "WEATHER"
    TECHNICAL = "TECHNICAL"
    LATE_AIRCRAFT = "LATE_AIRCRAFT"
    CREW = "CREW"
    AIRSPACE = "AIRSPACE"
    OTHER = "OTHER"


DELAY_REASON_LABELS: dict[DelayReasonCode, str] = {
    DelayReasonCode.WEATHER: "Неблагоприятные метеоусловия",
    DelayReasonCode.TECHNICAL: "Техническая неисправность воздушного судна",
    DelayReasonCode.LATE_AIRCRAFT: "Позднее прибытие воздушного судна с предыдущего рейса",
    DelayReasonCode.CREW: "Ограничения по рабочему времени экипажа",
    DelayReasonCode.AIRSPACE: "Ограничения на использование воздушного пространства",
    DelayReasonCode.OTHER: "Производственная причина авиакомпании",
}


class BoardFlight(BaseModel):
    flight_id: str
    carrier: str
    flight_number: str
    flight_date: dt.date
    origin: str
    destination: str
    terminal: str = "T1"
    gate: str = "A12"
    scheduled_departure: dt.datetime
    actual_departure: Optional[dt.datetime] = None
    delay_minutes: int = 0
    delay_hours: float = 0.0
    status: FlightStatus = FlightStatus.SCHEDULED
    delay_reason_code: Optional[DelayReasonCode] = None
    delay_reason: Optional[str] = None
    updated_at: dt.datetime


class CreateFlightRequest(BaseModel):
    flight_number: str = Field(..., min_length=3, max_length=12, examples=["SU-123"])
    flight_date: dt.date = Field(default=dt.date(2026, 10, 20))
    origin: str = Field(..., min_length=3, max_length=3, examples=["LED"])
    destination: str = Field(..., min_length=3, max_length=3, examples=["SVO"])
    scheduled_departure: dt.datetime
    terminal: str = Field(default="T1", max_length=8)
    gate: str = Field(default="A10", max_length=8)


class UpdateDelayRequest(BaseModel):
    delay_minutes: Optional[int] = Field(default=None, ge=0, le=2880)
    delay_hours: Optional[float] = Field(default=None, ge=0, le=48)
    actual_departure: Optional[dt.datetime] = None
    status: Optional[FlightStatus] = None
    reason_code: Optional[DelayReasonCode] = DelayReasonCode.WEATHER
    reason_text: Optional[str] = None


class BoardSettings(BaseModel):
    simulate_unavailable: bool = False


# =============================================================================
# 2. Hotel PMS Emulator
# =============================================================================

class PmsQuota(BaseModel):
    hotel_id: str
    date: dt.date
    total: int
    booked: int
    available: int


class PmsHotel(BaseModel):
    hotel_id: str
    name: str
    address: str
    distance_km: float
    phone: str
    quotas: list[PmsQuota] = Field(default_factory=list)


class UpdateQuotaRequest(BaseModel):
    date: dt.date
    total: int = Field(..., ge=0, le=500)


class BookingStatus(str, Enum):
    CONFIRMED = "confirmed"
    CANCELLED = "cancelled"


class CreateBookingRequest(BaseModel):
    hotel_id: Optional[str] = Field(default=None, description="Если не указан, PMS выберет первый отель со свободной квотой")
    date: dt.date = Field(default=dt.date(2026, 10, 20))
    passenger_name: str = Field(..., min_length=2, examples=["IVANOV IVAN"])
    pnr: Optional[str] = Field(default=None, examples=["ABC1234"])
    flight_number: str = Field(..., min_length=3, examples=["SU1234"])
    case_id: Optional[str] = Field(default=None, examples=["CASE-0001"])


class PmsBooking(BaseModel):
    booking_ref: str
    hotel_id: str
    hotel_name: str
    hotel_address: str
    date: dt.date
    room_number: str
    status: BookingStatus
    passenger_name: str
    pnr: Optional[str] = None
    flight_number: str
    case_id: Optional[str] = None
    message: str
    remaining_quota: int
    created_at: dt.datetime
    cancelled_at: Optional[dt.datetime] = None


class PmsSettings(BaseModel):
    force_no_quota: bool = False
    simulate_unavailable: bool = False


# =============================================================================
# 3. Transfer / Taxi Aggregator Emulator
# =============================================================================

class VehicleType(str, Enum):
    TAXI = "taxi"
    MINIVAN = "minivan"
    MINIBUS = "minibus"
    BUS = "bus"


class TransferOrderStatus(str, Enum):
    ACCEPTED = "accepted"
    DISPATCHED = "dispatched"
    ARRIVED = "arrived"
    COMPLETED = "completed"
    CANCELLED = "cancelled"


class TransferPassenger(BaseModel):
    full_name: str = Field(..., min_length=2, examples=["IVANOV IVAN"])
    pnr: Optional[str] = Field(default=None, examples=["ABC1234"])
    case_id: Optional[str] = Field(default=None, examples=["CASE-0001"])
    seat: Optional[str] = Field(default=None, examples=["12A"])


class DispatchTransferRequest(BaseModel):
    flight_number: str = Field(..., min_length=3, examples=["SU1234"])
    pickup_point: str = Field(default="Аэропорт Пулково, терминал 1, выход 3")
    dropoff_point: str = Field(default="Отель «Аэро Плаза» (Шоссейная ул., 2)")
    scheduled_at: Optional[dt.datetime] = None
    preferred_vehicle_type: Optional[VehicleType] = None
    passengers: list[TransferPassenger] = Field(..., min_length=1)


class UpdateTransferStatusRequest(BaseModel):
    status: TransferOrderStatus


class TransferOrder(BaseModel):
    order_id: str
    flight_number: str
    pickup_point: str
    dropoff_point: str
    scheduled_at: Optional[dt.datetime] = None
    passengers: list[TransferPassenger]
    passengers_count: int
    vehicle_type: VehicleType
    vehicle_label: str
    plate_number: str
    driver_name: str
    driver_phone: str
    eta_minutes: int
    status: TransferOrderStatus
    message: str
    created_at: dt.datetime
    updated_at: dt.datetime


class TransferSettings(BaseModel):
    simulate_no_vehicles: bool = False
    simulate_unavailable: bool = False


# =============================================================================
# 4. Shared / Logs / Health
# =============================================================================

class RequestLogEntry(BaseModel):
    id: int
    timestamp: dt.datetime
    system: str  # "board" | "pms" | "transfer"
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
