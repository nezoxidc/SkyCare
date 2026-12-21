from __future__ import annotations

import threading
from datetime import timedelta
from typing import Any

from fastapi import APIRouter, Query
from pydantic import BaseModel, Field

from app.store import DomainError
from app.time_utils import now_msk_naive, today_msk

router = APIRouter(prefix="/api/hotels", tags=["Отели (PMS API)"])

_IATA_DEFAULT_CITY: dict[str, str] = {
    "LED": "Санкт-Петербург",
    "DME": "Москва",
    "SVO": "Москва",
    "VKO": "Москва",
    "OVB": "Новосибирск",
    "AER": "Сочи",
    "KZN": "Казань",
    "SVX": "Екатеринбург",
    "IKT": "Иркутск",
}


class HotelCreateRequest(BaseModel):
    id: str | None = None
    name: str = Field(..., min_length=1, examples=["Тест Плаза"])
    address: str = Field(default="", examples=["Пулковское ш., 50"])
    city: str = Field(default="", examples=["Санкт-Петербург"])
    airport_iata: str = Field(default="LED", min_length=2, max_length=5, examples=["LED"])
    total_rooms: int = Field(default=20, ge=0, examples=[20])
    contact_phone: str = Field(default="", examples=["+7 (812) 555-01-99"])
    contact_email: str = Field(default="", examples=["booking@hotel.ru"])
    partner_name: str = Field(default="", examples=["ООО «Отель Партнёр»"])
    active: bool = True


class HotelUpdateRequest(BaseModel):
    name: str | None = Field(default=None, min_length=1)
    address: str | None = None
    city: str | None = None
    airport_iata: str | None = Field(default=None, min_length=2, max_length=5)
    total_rooms: int | None = Field(default=None, ge=0)
    contact_phone: str | None = None
    contact_email: str | None = None
    partner_name: str | None = None
    active: bool | None = None


class HotelSettingsRequest(BaseModel):
    simulate_unavailable: bool = False


class HotelBookingRequest(BaseModel):
    hotel_id: str | None = None
    airport_iata: str | None = None
    passenger_name: str = Field(..., min_length=1, examples=["IVANOV IVAN"])
    flight_number: str | None = Field(default=None, examples=["S71042"])
    pnr: str | None = Field(default=None, examples=["ABC123"])
    check_in: str | None = Field(default=None, examples=["2026-12-15"])
    check_out: str | None = Field(default=None, examples=["2026-12-16"])


def _initial_hotels() -> list[dict[str, Any]]:
    return [
        {
            "id": "HT-01",
            "name": "Аэро Плаза",
            "address": "Пулковское ш., 41",
            "city": "Санкт-Петербург",
            "airport_iata": "LED",
            "total_rooms": 40,
            "occupied_rooms": 0,
            "contact_phone": "+7 (812) 555-01-01",
            "contact_email": "booking@aeroplaza-led.ru",
            "partner_name": "ООО «Аэро Плаза»",
            "active": True,
        },
        {
            "id": "HT-02",
            "name": "Домодедово Эйр",
            "address": "Аэропорт Домодедово, стр. 7",
            "city": "Москва",
            "airport_iata": "DME",
            "total_rooms": 60,
            "occupied_rooms": 0,
            "contact_phone": "+7 (495) 555-02-02",
            "contact_email": "pms@dme-air-hotel.ru",
            "partner_name": "АО «Домодедово Отель»",
            "active": True,
        },
        {
            "id": "HT-03",
            "name": "Скайпорт Отель",
            "address": "ул. Мозжерина, 10",
            "city": "Новосибирск",
            "airport_iata": "OVB",
            "total_rooms": 35,
            "occupied_rooms": 0,
            "contact_phone": "+7 (383) 555-03-03",
            "contact_email": "desk@skyport-ovb.ru",
            "partner_name": "ООО «Скайпорт»",
            "active": True,
        },
    ]


class HotelStore:
    """In-memory synthetic hotel PMS emulator store (zero database access)."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self.hotels: list[dict[str, Any]] = []
        self.bookings: list[dict[str, Any]] = []
        self.simulate_unavailable: bool = False
        self._hotel_seq: int = 0
        self._booking_seq: int = 0
        self.reset()

    def reset(self) -> None:
        with self._lock:
            self.hotels = _initial_hotels()
            self.bookings = []
            self.simulate_unavailable = False
            self._hotel_seq = len(self.hotels)
            self._booking_seq = 0

    @staticmethod
    def _serialize_hotel(hotel: dict[str, Any]) -> dict[str, Any]:
        total = int(hotel["total_rooms"])
        occupied = int(hotel["occupied_rooms"])
        return {
            **hotel,
            "total_rooms": total,
            "occupied_rooms": occupied,
            "free_rooms": max(0, total - occupied),
        }

    def snapshot(self, airport_iata: str | None = None) -> dict[str, Any]:
        with self._lock:
            iata = airport_iata.strip().upper() if airport_iata else None
            hotels = [
                self._serialize_hotel(h)
                for h in self.hotels
                if not iata or h["airport_iata"] == iata
            ]
            bookings = [
                dict(b)
                for b in self.bookings
                if not iata or b.get("airport_iata") == iata
            ]
            return {
                "simulate_unavailable": self.simulate_unavailable,
                "hotels": hotels,
                "bookings": bookings,
            }

    def _find_hotel(self, hotel_id: str) -> dict[str, Any] | None:
        for h in self.hotels:
            if h["id"] == hotel_id:
                return h
        return None

    def create_hotel(self, req: HotelCreateRequest) -> dict[str, Any]:
        with self._lock:
            iata = req.airport_iata.strip().upper()
            if req.id:
                hotel_id = req.id.strip()
                if self._find_hotel(hotel_id) is not None:
                    raise DomainError(409, "HOTEL_ALREADY_EXISTS", f"Отель {hotel_id} уже существует")
            else:
                self._hotel_seq += 1
                hotel_id = f"HT-{self._hotel_seq:02d}"
                while self._find_hotel(hotel_id) is not None:
                    self._hotel_seq += 1
                    hotel_id = f"HT-{self._hotel_seq:02d}"

            city = req.city.strip() or _IATA_DEFAULT_CITY.get(iata, "")
            address = req.address.strip() or (f"Аэропорт {iata}, гостиничный комплекс" if iata else "")
            partner_name = req.partner_name.strip() or f"Партнёр «{req.name.strip()}»"
            hotel = {
                "id": hotel_id,
                "name": req.name.strip(),
                "address": address,
                "city": city,
                "airport_iata": iata,
                "total_rooms": req.total_rooms,
                "occupied_rooms": 0,
                "contact_phone": req.contact_phone.strip(),
                "contact_email": req.contact_email.strip(),
                "partner_name": partner_name,
                "active": req.active,
            }
            self.hotels.append(hotel)
            return self._serialize_hotel(hotel)

    def update_hotel(self, hotel_id: str, req: HotelUpdateRequest) -> dict[str, Any]:
        with self._lock:
            hotel = self._find_hotel(hotel_id)
            if hotel is None:
                raise DomainError(404, "HOTEL_NOT_FOUND", f"Отель {hotel_id} не найден")
            data = req.model_dump(exclude_unset=True)
            for field, value in data.items():
                if value is None:
                    continue
                if field == "airport_iata":
                    hotel[field] = value.strip().upper()
                elif isinstance(value, str):
                    hotel[field] = value.strip()
                else:
                    hotel[field] = value
            return self._serialize_hotel(hotel)

    def create_booking(self, req: HotelBookingRequest) -> dict[str, Any]:
        with self._lock:
            if self.simulate_unavailable:
                raise DomainError(
                    503,
                    "HOTEL_API_UNAVAILABLE",
                    "PMS API отелей временно недоступен (симуляция 503)",
                )

            selected: dict[str, Any] | None = None
            if req.hotel_id:
                target = self._find_hotel(req.hotel_id.strip())
                if target is None:
                    raise DomainError(404, "HOTEL_NOT_FOUND", f"Отель {req.hotel_id} не найден")
                if target["active"] and (target["total_rooms"] - target["occupied_rooms"]) > 0:
                    selected = target
            else:
                iata = req.airport_iata.strip().upper() if req.airport_iata else None
                if iata and any(h["airport_iata"] == iata for h in self.hotels):
                    candidates = [h for h in self.hotels if h["airport_iata"] == iata]
                else:
                    candidates = list(self.hotels)
                for h in candidates:
                    if h["active"] and (h["total_rooms"] - h["occupied_rooms"]) > 0:
                        selected = h
                        break

            if selected is None:
                raise DomainError(
                    409,
                    "NO_ROOMS_AVAILABLE",
                    "Нет свободных номеров в доступных отелях-партнёрах",
                )

            today = today_msk()
            check_in = (req.check_in or today.isoformat()).strip()
            check_out = (req.check_out or (today + timedelta(days=1)).isoformat()).strip()

            selected["occupied_rooms"] += 1
            self._booking_seq += 1
            booking_id = f"BRN-{self._booking_seq:04d}"
            record = {
                "booking_id": booking_id,
                "hotel_id": selected["id"],
                "hotel_name": selected["name"],
                "address": selected["address"],
                "city": selected["city"],
                "airport_iata": selected["airport_iata"],
                "passenger_name": req.passenger_name.strip(),
                "flight_number": req.flight_number.strip() if req.flight_number else None,
                "pnr": req.pnr.strip().upper() if req.pnr else None,
                "check_in": check_in,
                "check_out": check_out,
                "status": "booked",
                "created_at": now_msk_naive().isoformat(timespec="seconds"),
            }
            self.bookings.insert(0, record)
            return dict(record)

    def cancel_booking(self, booking_id: str) -> dict[str, Any]:
        with self._lock:
            target = next((b for b in self.bookings if b["booking_id"] == booking_id), None)
            if target is None:
                raise DomainError(404, "BOOKING_NOT_FOUND", f"Бронирование {booking_id} не найдено")
            if target["status"] == "booked":
                target["status"] = "cancelled"
                hotel = self._find_hotel(target["hotel_id"])
                if hotel is not None:
                    hotel["occupied_rooms"] = max(0, int(hotel["occupied_rooms"]) - 1)
            return dict(target)


hotel_store = HotelStore()


@router.get("", summary="Список отелей-партнёров и бронирований")
def list_hotels(
    airport_iata: str | None = Query(default=None, description="Фильтр по коду аэропорта (например LED, DME, OVB)"),
) -> dict[str, Any]:
    return hotel_store.snapshot(airport_iata=airport_iata)


@router.post("", summary="Добавить синтетический отель-партнёр")
def create_hotel(req: HotelCreateRequest) -> dict[str, Any]:
    return hotel_store.create_hotel(req)


@router.put("/settings", summary="Настройки симуляции сбоя PMS API отелей")
def update_hotel_settings(req: HotelSettingsRequest) -> dict[str, bool]:
    hotel_store.simulate_unavailable = req.simulate_unavailable
    return {"simulate_unavailable": hotel_store.simulate_unavailable}


@router.patch("/{hotel_id}", summary="Обновить параметры синтетического отеля")
def update_hotel(hotel_id: str, req: HotelUpdateRequest) -> dict[str, Any]:
    return hotel_store.update_hotel(hotel_id, req)


@router.post("/bookings", summary="Забронировать номер пассажиру в отеле-партнёре")
def create_booking(req: HotelBookingRequest) -> dict[str, Any]:
    return hotel_store.create_booking(req)


@router.post("/bookings/{booking_id}/cancel", summary="Отменить бронирование и освободить номер")
def cancel_booking(booking_id: str) -> dict[str, Any]:
    return hotel_store.cancel_booking(booking_id)
