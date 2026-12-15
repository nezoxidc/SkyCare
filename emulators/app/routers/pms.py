from __future__ import annotations

from datetime import date
from typing import Optional

from fastapi import APIRouter, Query

from app.schemas import (
    BookingStatus,
    CreateBookingRequest,
    PmsBooking,
    PmsHotel,
    PmsQuota,
    PmsSettings,
    UpdateQuotaRequest,
)
from app.store import store

router = APIRouter(prefix="/api/pms", tags=["2. Система отеля (PMS)"])


@router.get(
    "/hotels",
    response_model=list[PmsHotel],
    summary="Список гостиниц-партнёров и их квот",
)
def list_hotels() -> list[PmsHotel]:
    return store.list_hotels()


@router.get(
    "/hotels/{hotel_id}/quota",
    response_model=PmsQuota,
    summary="Получить квоту номеров отеля на дату",
)
def get_quota(hotel_id: str, qdate: date = Query(..., alias="date")) -> PmsQuota:
    return store.get_quota(hotel_id, qdate)


@router.put(
    "/hotels/{hotel_id}/quota",
    response_model=PmsQuota,
    summary="Изменить общую квоту номеров отеля на дату",
)
def update_quota(hotel_id: str, req: UpdateQuotaRequest) -> PmsQuota:
    return store.update_quota(hotel_id, req.date, req.total)


@router.get(
    "/bookings",
    response_model=list[PmsBooking],
    summary="Список броней, принятых PMS",
)
def list_bookings(
    hotel_id: Optional[str] = Query(default=None),
    qdate: Optional[date] = Query(default=None, alias="date"),
    status: Optional[BookingStatus] = Query(default=None),
) -> list[PmsBooking]:
    return store.list_bookings(hotel_id=hotel_id, qdate=qdate, status=status)


@router.post(
    "/bookings",
    response_model=PmsBooking,
    summary="Забронировать номер из квоты отеля",
    description="При наличии квоты отвечает «Запрос принят, номер из квоты забронирован». При отсутствии мест возвращает 409 NO_QUOTA.",
)
def create_booking(req: CreateBookingRequest) -> PmsBooking:
    return store.create_booking(req)


@router.delete(
    "/bookings/{booking_ref}",
    response_model=PmsBooking,
    summary="Отменить бронь и вернуть номер в квоту",
)
def cancel_booking(booking_ref: str) -> PmsBooking:
    return store.cancel_booking(booking_ref)


@router.put(
    "/settings",
    response_model=PmsSettings,
    summary="Настройки симуляции PMS (переполнение квоты / недоступность 503)",
)
def update_pms_settings(settings: PmsSettings) -> PmsSettings:
    store.pms_settings = settings
    return store.pms_settings
