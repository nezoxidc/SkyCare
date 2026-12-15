from __future__ import annotations

import re
import threading
from collections import deque
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta
from typing import Any, Optional

from app.schemas import (
    BoardFlight,
    BoardSettings,
    BookingStatus,
    CreateBookingRequest,
    CreateFlightRequest,
    DELAY_REASON_LABELS,
    DelayReasonCode,
    DispatchTransferRequest,
    FlightStatus,
    PmsBooking,
    PmsHotel,
    PmsQuota,
    PmsSettings,
    RequestLogEntry,
    TransferOrder,
    TransferOrderStatus,
    TransferPassenger,
    TransferSettings,
    UpdateDelayRequest,
    VehicleType,
)

DEMO_DATE = date(2026, 10, 20)

VEHICLE_CATALOG: dict[VehicleType, dict[str, Any]] = {
    VehicleType.TAXI: {
        "label": "Такси (комфорт, до 3 мест)",
        "capacity": 3,
        "plates": ["А742КМ198", "Е219ОР198", "К508ТХ198"],
        "drivers": [
            ("Алексей Смирнов", "+7 921 555-01-11"),
            ("Дмитрий Орлов", "+7 921 555-01-22"),
            ("Игорь Волков", "+7 921 555-01-33"),
        ],
        "eta": 7,
    },
    VehicleType.MINIVAN: {
        "label": "Минивэн (до 6 мест)",
        "capacity": 6,
        "plates": ["М304АВ198", "Н615УС198"],
        "drivers": [
            ("Сергей Петров", "+7 921 555-02-44"),
            ("Андрей Кузнецов", "+7 921 555-02-55"),
        ],
        "eta": 11,
    },
    VehicleType.MINIBUS: {
        "label": "Микроавтобус Mercedes Sprinter (до 18 мест)",
        "capacity": 18,
        "plates": ["О812ВН198", "Р920ЕК198"],
        "drivers": [
            ("Виктор Соколов", "+7 921 555-03-66"),
            ("Николай Морозов", "+7 921 555-03-77"),
        ],
        "eta": 16,
    },
    VehicleType.BUS: {
        "label": "Автобус Yutong (до 45 мест)",
        "capacity": 45,
        "plates": ["Т101ММ198", "Х404СС198"],
        "drivers": [
            ("Олег Лебедев", "+7 921 555-04-88"),
            ("Павел Новиков", "+7 921 555-04-99"),
        ],
        "eta": 22,
    },
}


def normalize_flight_ref(value: str) -> str:
    return re.sub(r"[\s\-]+", "", value.strip().upper())


def select_vehicle_type(passengers_count: int, preferred: Optional[VehicleType] = None) -> VehicleType:
    if preferred is not None and VEHICLE_CATALOG[preferred]["capacity"] >= passengers_count:
        return preferred
    if passengers_count <= 3:
        return VehicleType.TAXI
    if passengers_count <= 6:
        return VehicleType.MINIVAN
    if passengers_count <= 18:
        return VehicleType.MINIBUS
    return VehicleType.BUS


class DomainError(Exception):
    def __init__(self, status_code: int, code: str, message: str, details: Optional[dict[str, Any]] = None):
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.details = details or {}


@dataclass
class HotelRecord:
    hotel_id: str
    name: str
    address: str
    distance_km: float
    phone: str
    quotas: dict[date, tuple[int, int]] = field(default_factory=dict)  # date -> (total, booked)
    room_seq: int = 300


class EmulatorStore:
    """In-memory state for all three external system emulators + HTTP request log."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._logs: deque[RequestLogEntry] = deque(maxlen=200)
        self._log_seq = 0
        self.reset()

    def reset(self) -> None:
        with self._lock:
            now = datetime.now().replace(microsecond=0)

            # 1. Airport Board state (matches SkyCare DemoDataLoader + SU123 from task prompt)
            self._flight_seq = 1004
            self._flights: dict[str, BoardFlight] = {}
            self.board_settings = BoardSettings()

            seed_flights = [
                BoardFlight(
                    flight_id="FL-1001",
                    carrier="SU",
                    flight_number="SU1234",
                    flight_date=DEMO_DATE,
                    origin="LED",
                    destination="SVO",
                    terminal="T1",
                    gate="A12",
                    scheduled_departure=datetime(2026, 10, 20, 14, 30),
                    actual_departure=datetime(2026, 10, 20, 23, 10),
                    delay_minutes=520,
                    delay_hours=round(520 / 60, 2),
                    status=FlightStatus.DELAYED,
                    delay_reason_code=DelayReasonCode.WEATHER,
                    delay_reason="Неблагоприятные метеоусловия в аэропорту вылета (сильный боковой ветер)",
                    updated_at=now,
                ),
                BoardFlight(
                    flight_id="FL-1002",
                    carrier="SU",
                    flight_number="SU1500",
                    flight_date=DEMO_DATE,
                    origin="SVO",
                    destination="LED",
                    terminal="B",
                    gate="104",
                    scheduled_departure=datetime(2026, 10, 20, 9, 0),
                    actual_departure=None,
                    delay_minutes=0,
                    delay_hours=0.0,
                    status=FlightStatus.SCHEDULED,
                    delay_reason_code=None,
                    delay_reason=None,
                    updated_at=now,
                ),
                BoardFlight(
                    flight_id="FL-1003",
                    carrier="SU",
                    flight_number="SU2100",
                    flight_date=DEMO_DATE,
                    origin="LED",
                    destination="KGD",
                    terminal="T1",
                    gate="A07",
                    scheduled_departure=datetime(2026, 10, 20, 22, 30),
                    actual_departure=datetime(2026, 10, 21, 5, 0),
                    delay_minutes=390,
                    delay_hours=6.5,
                    status=FlightStatus.DELAYED,
                    delay_reason_code=DelayReasonCode.LATE_AIRCRAFT,
                    delay_reason=DELAY_REASON_LABELS[DelayReasonCode.LATE_AIRCRAFT],
                    updated_at=now,
                ),
                BoardFlight(
                    flight_id="FL-1004",
                    carrier="SU",
                    flight_number="SU123",
                    flight_date=DEMO_DATE,
                    origin="LED",
                    destination="AER",
                    terminal="T1",
                    gate="A15",
                    scheduled_departure=datetime(2026, 10, 20, 12, 0),
                    actual_departure=datetime(2026, 10, 20, 17, 0),
                    delay_minutes=300,
                    delay_hours=5.0,
                    status=FlightStatus.DELAYED,
                    delay_reason_code=DelayReasonCode.TECHNICAL,
                    delay_reason="Дополнительная техническая проверка воздушного судна",
                    updated_at=now,
                ),
            ]
            for f in seed_flights:
                self._flights[f.flight_id] = f

            # 2. Hotel PMS state
            self._booking_seq = 0
            self._bookings: dict[str, PmsBooking] = {}
            self.pms_settings = PmsSettings()
            self._hotels: dict[str, HotelRecord] = {
                "HT-01": HotelRecord(
                    hotel_id="HT-01",
                    name="Аэро Плаза",
                    address="Шоссейная ул., 2",
                    distance_km=1.2,
                    phone="+7 812 000-00-00",
                    quotas={DEMO_DATE: (5, 0)},
                    room_seq=300,
                ),
                "HT-02": HotelRecord(
                    hotel_id="HT-02",
                    name="Скай Инн Пулково",
                    address="Пулковское ш., 41",
                    distance_km=2.4,
                    phone="+7 812 111-22-33",
                    quotas={DEMO_DATE: (3, 0)},
                    room_seq=500,
                ),
            }

            # 3. Transfer Dispatch state
            self._transfer_seq = 0
            self._transfers: dict[str, TransferOrder] = {}
            self.transfer_settings = TransferSettings()

    # -------------------------------------------------------------------------
    # Logs
    # -------------------------------------------------------------------------

    def add_log(
        self,
        system: str,
        method: str,
        path: str,
        status_code: int,
        duration_ms: float,
        request_body: Any = None,
        response_body: Any = None,
    ) -> RequestLogEntry:
        with self._lock:
            self._log_seq += 1
            entry = RequestLogEntry(
                id=self._log_seq,
                timestamp=datetime.now().replace(microsecond=0),
                system=system,
                method=method,
                path=path,
                status_code=status_code,
                duration_ms=round(duration_ms, 2),
                request_body=request_body,
                response_body=response_body,
            )
            self._logs.appendleft(entry)
            return entry

    def list_logs(self, system: Optional[str] = None, limit: int = 100) -> list[RequestLogEntry]:
        with self._lock:
            items = list(self._logs)
            if system:
                items = [x for x in items if x.system == system]
            return items[: max(1, min(limit, 200))]

    def clear_logs(self) -> None:
        with self._lock:
            self._logs.clear()

    # -------------------------------------------------------------------------
    # 1. Airport Board operations
    # -------------------------------------------------------------------------

    def _check_board_available(self) -> None:
        if self.board_settings.simulate_unavailable:
            raise DomainError(
                503,
                "BOARD_UNAVAILABLE",
                "Эмулятор онлайн-табло аэропорта временно недоступен (режим симуляции сбоя)",
            )

    def _find_flight_locked(self, flight_ref: str, flight_date: Optional[date] = None) -> BoardFlight:
        if flight_ref in self._flights:
            return self._flights[flight_ref]

        norm = normalize_flight_ref(flight_ref)
        matches = [
            f
            for f in self._flights.values()
            if normalize_flight_ref(f.flight_id) == norm or normalize_flight_ref(f.flight_number) == norm
        ]
        if flight_date is not None:
            matches = [f for f in matches if f.flight_date == flight_date]
        if not matches:
            raise DomainError(
                404,
                "FLIGHT_NOT_FOUND",
                f"Рейс «{flight_ref}» не найден на онлайн-табло",
                {"flight_ref": flight_ref},
            )
        return matches[0]

    def list_flights(
        self,
        flight_date: Optional[date] = None,
        status: Optional[FlightStatus] = None,
        airport: Optional[str] = None,
    ) -> list[BoardFlight]:
        with self._lock:
            self._check_board_available()
            result = list(self._flights.values())
            if flight_date:
                result = [f for f in result if f.flight_date == flight_date]
            if status:
                result = [f for f in result if f.status == status]
            if airport:
                code = airport.strip().upper()
                result = [f for f in result if f.origin == code or f.destination == code]
            return sorted(result, key=lambda x: (x.flight_date, x.scheduled_departure, x.flight_id))

    def get_flight(self, flight_ref: str, flight_date: Optional[date] = None) -> BoardFlight:
        with self._lock:
            self._check_board_available()
            return self._find_flight_locked(flight_ref, flight_date)

    def create_flight(self, req: CreateFlightRequest) -> BoardFlight:
        with self._lock:
            norm_number = normalize_flight_ref(req.flight_number)
            for existing in self._flights.values():
                if normalize_flight_ref(existing.flight_number) == norm_number and existing.flight_date == req.flight_date:
                    raise DomainError(
                        409,
                        "FLIGHT_ALREADY_EXISTS",
                        f"Рейс {norm_number} на {req.flight_date} уже есть на табло",
                    )

            self._flight_seq += 1
            flight_id = f"FL-{self._flight_seq}"
            carrier = re.match(r"^[A-Z0-9]{2}", norm_number)
            carrier_code = carrier.group(0) if carrier else "SU"
            flight = BoardFlight(
                flight_id=flight_id,
                carrier=carrier_code,
                flight_number=norm_number,
                flight_date=req.flight_date,
                origin=req.origin.strip().upper(),
                destination=req.destination.strip().upper(),
                terminal=req.terminal.strip(),
                gate=req.gate.strip(),
                scheduled_departure=req.scheduled_departure.replace(microsecond=0),
                actual_departure=None,
                delay_minutes=0,
                delay_hours=0.0,
                status=FlightStatus.SCHEDULED,
                delay_reason_code=None,
                delay_reason=None,
                updated_at=datetime.now().replace(microsecond=0),
            )
            self._flights[flight_id] = flight
            return flight

    def update_delay(self, flight_ref: str, req: UpdateDelayRequest) -> BoardFlight:
        with self._lock:
            flight = self._find_flight_locked(flight_ref)
            now = datetime.now().replace(microsecond=0)

            if req.status == FlightStatus.CANCELLED:
                reason_code = req.reason_code or DelayReasonCode.OTHER
                reason_text = (req.reason_text or "").strip() or DELAY_REASON_LABELS[reason_code]
                updated = flight.model_copy(
                    update={
                        "status": FlightStatus.CANCELLED,
                        "actual_departure": None,
                        "delay_minutes": 0,
                        "delay_hours": 0.0,
                        "delay_reason_code": reason_code,
                        "delay_reason": reason_text,
                        "updated_at": now,
                    }
                )
                self._flights[flight.flight_id] = updated
                return updated

            delay_minutes: Optional[int] = None
            actual_departure: Optional[datetime] = None

            if req.actual_departure is not None:
                actual_clean = req.actual_departure.replace(microsecond=0)
                if actual_clean < flight.scheduled_departure:
                    raise DomainError(
                        422,
                        "INVALID_DELAY",
                        "Фактическое время вылета не может быть раньше планового",
                    )
                delay_minutes = int((actual_clean - flight.scheduled_departure).total_seconds() // 60)
                actual_departure = actual_clean
            elif req.delay_minutes is not None:
                delay_minutes = req.delay_minutes
                actual_departure = flight.scheduled_departure + timedelta(minutes=delay_minutes)
            elif req.delay_hours is not None:
                delay_minutes = int(round(req.delay_hours * 60))
                actual_departure = flight.scheduled_departure + timedelta(minutes=delay_minutes)
            else:
                raise DomainError(
                    400,
                    "BAD_REQUEST",
                    "Укажите delay_minutes, delay_hours, actual_departure или status=cancelled",
                )

            if delay_minutes == 0:
                updated = flight.model_copy(
                    update={
                        "status": FlightStatus.SCHEDULED,
                        "actual_departure": None,
                        "delay_minutes": 0,
                        "delay_hours": 0.0,
                        "delay_reason_code": None,
                        "delay_reason": None,
                        "updated_at": now,
                    }
                )
            else:
                reason_code = req.reason_code or DelayReasonCode.OTHER
                reason_text = (req.reason_text or "").strip() or DELAY_REASON_LABELS[reason_code]
                updated = flight.model_copy(
                    update={
                        "status": FlightStatus.DELAYED,
                        "actual_departure": actual_departure,
                        "delay_minutes": delay_minutes,
                        "delay_hours": round(delay_minutes / 60, 2),
                        "delay_reason_code": reason_code,
                        "delay_reason": reason_text,
                        "updated_at": now,
                    }
                )

            self._flights[flight.flight_id] = updated
            return updated

    def reset_flight_delay(self, flight_ref: str) -> BoardFlight:
        return self.update_delay(flight_ref, UpdateDelayRequest(delay_minutes=0))

    # -------------------------------------------------------------------------
    # 2. Hotel PMS operations
    # -------------------------------------------------------------------------

    def _check_pms_available(self) -> None:
        if self.pms_settings.simulate_unavailable:
            raise DomainError(
                503,
                "PMS_UNAVAILABLE",
                "Эмулятор PMS гостиницы временно недоступен (режим симуляции сбоя)",
            )

    def _hotel_to_schema(self, rec: HotelRecord) -> PmsHotel:
        quotas = [
            PmsQuota(
                hotel_id=rec.hotel_id,
                date=qdate,
                total=total,
                booked=booked,
                available=max(0, total - booked),
            )
            for qdate, (total, booked) in sorted(rec.quotas.items())
        ]
        return PmsHotel(
            hotel_id=rec.hotel_id,
            name=rec.name,
            address=rec.address,
            distance_km=rec.distance_km,
            phone=rec.phone,
            quotas=quotas,
        )

    def list_hotels(self) -> list[PmsHotel]:
        with self._lock:
            self._check_pms_available()
            return [self._hotel_to_schema(h) for h in self._hotels.values()]

    def get_quota(self, hotel_id: str, qdate: date) -> PmsQuota:
        with self._lock:
            self._check_pms_available()
            hotel = self._hotels.get(hotel_id)
            if not hotel:
                raise DomainError(404, "HOTEL_NOT_FOUND", f"Отель «{hotel_id}» не найден в PMS")
            total, booked = hotel.quotas.get(qdate, (0, 0))
            return PmsQuota(
                hotel_id=hotel_id,
                date=qdate,
                total=total,
                booked=booked,
                available=max(0, total - booked),
            )

    def update_quota(self, hotel_id: str, qdate: date, total: int) -> PmsQuota:
        with self._lock:
            hotel = self._hotels.get(hotel_id)
            if not hotel:
                raise DomainError(404, "HOTEL_NOT_FOUND", f"Отель «{hotel_id}» не найден в PMS")
            _, booked = hotel.quotas.get(qdate, (0, 0))
            if total < booked:
                raise DomainError(
                    409,
                    "QUOTA_BELOW_BOOKED",
                    f"Нельзя установить квоту {total}: уже забронировано {booked} номеров",
                    {"booked": booked, "requested_total": total},
                )
            hotel.quotas[qdate] = (total, booked)
            return PmsQuota(
                hotel_id=hotel_id,
                date=qdate,
                total=total,
                booked=booked,
                available=total - booked,
            )

    def create_booking(self, req: CreateBookingRequest) -> PmsBooking:
        with self._lock:
            self._check_pms_available()
            if self.pms_settings.force_no_quota:
                raise DomainError(
                    409,
                    "NO_QUOTA",
                    "Отказ PMS: свободных номеров по квоте нет (включён режим симуляции переполнения)",
                    {"date": str(req.date)},
                )

            candidates: list[HotelRecord]
            if req.hotel_id:
                hotel = self._hotels.get(req.hotel_id)
                if not hotel:
                    raise DomainError(404, "HOTEL_NOT_FOUND", f"Отель «{req.hotel_id}» не найден в PMS")
                candidates = [hotel]
            else:
                candidates = list(self._hotels.values())

            chosen: Optional[HotelRecord] = None
            for h in candidates:
                total, booked = h.quotas.get(req.date, (0, 0))
                if booked < total:
                    chosen = h
                    break

            if chosen is None:
                raise DomainError(
                    409,
                    "NO_QUOTA",
                    "Свободных номеров по квоте нет — требуется ручное расселение",
                    {"hotel_id": req.hotel_id, "date": str(req.date)},
                )

            total, booked = chosen.quotas[req.date]
            booked += 1
            chosen.quotas[req.date] = (total, booked)
            chosen.room_seq += 1

            self._booking_seq += 1
            booking_ref = f"PMS-BRN-{self._booking_seq:04d}"
            booking = PmsBooking(
                booking_ref=booking_ref,
                hotel_id=chosen.hotel_id,
                hotel_name=chosen.name,
                hotel_address=chosen.address,
                date=req.date,
                room_number=str(chosen.room_seq),
                status=BookingStatus.CONFIRMED,
                passenger_name=req.passenger_name.strip(),
                pnr=req.pnr.strip().upper() if req.pnr else None,
                flight_number=normalize_flight_ref(req.flight_number),
                case_id=req.case_id.strip() if req.case_id else None,
                message="Запрос принят, номер из квоты забронирован",
                remaining_quota=total - booked,
                created_at=datetime.now().replace(microsecond=0),
                cancelled_at=None,
            )
            self._bookings[booking_ref] = booking
            return booking

    def list_bookings(
        self,
        hotel_id: Optional[str] = None,
        qdate: Optional[date] = None,
        status: Optional[BookingStatus] = None,
    ) -> list[PmsBooking]:
        with self._lock:
            self._check_pms_available()
            items = list(self._bookings.values())
            if hotel_id:
                items = [b for b in items if b.hotel_id == hotel_id]
            if qdate:
                items = [b for b in items if b.date == qdate]
            if status:
                items = [b for b in items if b.status == status]
            return sorted(items, key=lambda b: b.created_at, reverse=True)

    def cancel_booking(self, booking_ref: str) -> PmsBooking:
        with self._lock:
            self._check_pms_available()
            booking = self._bookings.get(booking_ref)
            if not booking:
                raise DomainError(404, "BOOKING_NOT_FOUND", f"Бронь «{booking_ref}» не найдена в PMS")
            if booking.status == BookingStatus.CANCELLED:
                raise DomainError(409, "ALREADY_CANCELLED", f"Бронь «{booking_ref}» уже отменена")

            hotel = self._hotels[booking.hotel_id]
            total, booked = hotel.quotas.get(booking.date, (0, 0))
            booked = max(0, booked - 1)
            hotel.quotas[booking.date] = (total, booked)

            updated = booking.model_copy(
                update={
                    "status": BookingStatus.CANCELLED,
                    "message": "Бронь отменена, номер возвращён в квоту",
                    "remaining_quota": max(0, total - booked),
                    "cancelled_at": datetime.now().replace(microsecond=0),
                }
            )
            self._bookings[booking_ref] = updated
            return updated

    # -------------------------------------------------------------------------
    # 3. Transfer Dispatch operations
    # -------------------------------------------------------------------------

    def _check_transfer_available(self) -> None:
        if self.transfer_settings.simulate_unavailable:
            raise DomainError(
                503,
                "TRANSFER_UNAVAILABLE",
                "Эмулятор службы трансфера временно недоступен (режим симуляции сбоя)",
            )

    def _build_vehicle_assignment(self, vtype: VehicleType, seq: int) -> tuple[str, str, str, str, int]:
        meta = VEHICLE_CATALOG[vtype]
        plate = meta["plates"][(seq - 1) % len(meta["plates"])]
        driver_name, driver_phone = meta["drivers"][(seq - 1) % len(meta["drivers"])]
        return meta["label"], plate, driver_name, driver_phone, meta["eta"]

    def dispatch_transfer(self, req: DispatchTransferRequest) -> TransferOrder:
        with self._lock:
            self._check_transfer_available()
            if self.transfer_settings.simulate_no_vehicles:
                raise DomainError(
                    409,
                    "NO_VEHICLES_AVAILABLE",
                    "Нет свободного транспорта на подачу (включён режим симуляции дефицита машин)",
                )

            self._transfer_seq += 1
            order_id = f"TRF-{self._transfer_seq:04d}"
            passengers_count = len(req.passengers)
            vtype = select_vehicle_type(passengers_count, req.preferred_vehicle_type)
            label, plate, driver_name, driver_phone, eta = self._build_vehicle_assignment(vtype, self._transfer_seq)
            now = datetime.now().replace(microsecond=0)

            order = TransferOrder(
                order_id=order_id,
                flight_number=normalize_flight_ref(req.flight_number),
                pickup_point=req.pickup_point.strip(),
                dropoff_point=req.dropoff_point.strip(),
                scheduled_at=req.scheduled_at.replace(microsecond=0) if req.scheduled_at else None,
                passengers=list(req.passengers),
                passengers_count=passengers_count,
                vehicle_type=vtype,
                vehicle_label=label,
                plate_number=plate,
                driver_name=driver_name,
                driver_phone=driver_phone,
                eta_minutes=eta,
                status=TransferOrderStatus.ACCEPTED,
                message=f"Список из {passengers_count} пасс. принят диспетчером. Назначен транспорт: {label} ({plate})",
                created_at=now,
                updated_at=now,
            )
            self._transfers[order_id] = order
            return order

    def list_transfers(
        self,
        status: Optional[TransferOrderStatus] = None,
        flight_number: Optional[str] = None,
    ) -> list[TransferOrder]:
        with self._lock:
            self._check_transfer_available()
            items = list(self._transfers.values())
            if status:
                items = [o for o in items if o.status == status]
            if flight_number:
                norm = normalize_flight_ref(flight_number)
                items = [o for o in items if normalize_flight_ref(o.flight_number) == norm]
            return sorted(items, key=lambda o: o.created_at, reverse=True)

    def get_transfer(self, order_id: str) -> TransferOrder:
        with self._lock:
            self._check_transfer_available()
            order = self._transfers.get(order_id)
            if not order:
                raise DomainError(404, "TRANSFER_ORDER_NOT_FOUND", f"Заявка на трансфер «{order_id}» не найдена")
            return order

    def add_passenger_to_transfer(self, order_id: str, passenger: TransferPassenger) -> TransferOrder:
        with self._lock:
            self._check_transfer_available()
            order = self._transfers.get(order_id)
            if not order:
                raise DomainError(404, "TRANSFER_ORDER_NOT_FOUND", f"Заявка на трансфер «{order_id}» не найдена")
            if order.status in (TransferOrderStatus.COMPLETED, TransferOrderStatus.CANCELLED):
                raise DomainError(
                    409,
                    "INVALID_STATE",
                    f"Нельзя добавить пассажира в заявку со статусом «{order.status.value}»",
                )

            new_passengers = [*order.passengers, passenger]
            new_count = len(new_passengers)
            new_vtype = select_vehicle_type(new_count, order.vehicle_type)
            now = datetime.now().replace(microsecond=0)

            updates: dict[str, Any] = {
                "passengers": new_passengers,
                "passengers_count": new_count,
                "updated_at": now,
            }
            if new_vtype != order.vehicle_type:
                label, plate, driver_name, driver_phone, eta = self._build_vehicle_assignment(new_vtype, self._transfer_seq)
                updates.update(
                    {
                        "vehicle_type": new_vtype,
                        "vehicle_label": label,
                        "plate_number": plate,
                        "driver_name": driver_name,
                        "driver_phone": driver_phone,
                        "eta_minutes": eta,
                        "message": f"Пассажир добавлен ({new_count} чел.). Транспорт увеличен до: {label} ({plate})",
                    }
                )
            else:
                updates["message"] = f"Пассажир добавлен в список подачи ({new_count} чел.)"

            updated = order.model_copy(update=updates)
            self._transfers[order_id] = updated
            return updated

    def update_transfer_status(self, order_id: str, new_status: TransferOrderStatus) -> TransferOrder:
        with self._lock:
            order = self._transfers.get(order_id)
            if not order:
                raise DomainError(404, "TRANSFER_ORDER_NOT_FOUND", f"Заявка на трансфер «{order_id}» не найдена")

            status_messages = {
                TransferOrderStatus.ACCEPTED: "Заявка принята диспетчером",
                TransferOrderStatus.DISPATCHED: f"Транспорт ({order.plate_number}) выехал к терминалу",
                TransferOrderStatus.ARRIVED: f"Транспорт ({order.plate_number}) подан к точке посадки",
                TransferOrderStatus.COMPLETED: "Перевозка пассажиров завершена",
                TransferOrderStatus.CANCELLED: "Заявка на трансфер отменена",
            }
            updated = order.model_copy(
                update={
                    "status": new_status,
                    "message": status_messages[new_status],
                    "updated_at": datetime.now().replace(microsecond=0),
                }
            )
            self._transfers[order_id] = updated
            return updated

    def cancel_transfer(self, order_id: str) -> TransferOrder:
        with self._lock:
            self._check_transfer_available()
            return self.update_transfer_status(order_id, TransferOrderStatus.CANCELLED)


store = EmulatorStore()
