from __future__ import annotations

from datetime import date
from typing import Optional

from fastapi import APIRouter, Query

from app.schemas import (
    BoardFlight,
    BoardSettings,
    CreateFlightRequest,
    FlightStatus,
    UpdateDelayRequest,
)
from app.store import store

router = APIRouter(prefix="/api/board", tags=["1. Онлайн-табло аэропорта"])


@router.get(
    "/flights",
    response_model=list[BoardFlight],
    summary="Список рейсов на онлайн-табло",
    description="Имитация API онлайн-табло аэропорта / системы авиакомпании. Поддерживает фильтры по дате, статусу и коду аэропорта.",
)
def list_flights(
    flight_date: Optional[date] = Query(default=None, alias="date"),
    status: Optional[FlightStatus] = Query(default=None),
    airport: Optional[str] = Query(default=None),
) -> list[BoardFlight]:
    return store.list_flights(flight_date=flight_date, status=status, airport=airport)


@router.get(
    "/flights/{flight_ref}",
    response_model=BoardFlight,
    summary="Получить статус, время и причину задержки рейса",
    description="Поиск по ID рейса (FL-1001) или номеру рейса (SU1234, SU-123). Именно сюда обращается бэкенд SkyCare.",
)
def get_flight(
    flight_ref: str,
    flight_date: Optional[date] = Query(default=None, alias="date"),
) -> BoardFlight:
    return store.get_flight(flight_ref, flight_date=flight_date)


@router.post(
    "/flights",
    response_model=BoardFlight,
    summary="Добавить рейс на онлайн-табло",
)
def create_flight(req: CreateFlightRequest) -> BoardFlight:
    return store.create_flight(req)


@router.patch(
    "/flights/{flight_ref}/delay",
    response_model=BoardFlight,
    summary="Установить или изменить задержку и её причину",
    description="Принимает delay_minutes, delay_hours или actual_departure, а также код и описание причины задержки.",
)
def update_delay(flight_ref: str, req: UpdateDelayRequest) -> BoardFlight:
    return store.update_delay(flight_ref, req)


@router.post(
    "/flights/{flight_ref}/reset",
    response_model=BoardFlight,
    summary="Сбросить задержку рейса (вернуть по расписанию)",
)
def reset_flight_delay(flight_ref: str) -> BoardFlight:
    return store.reset_flight_delay(flight_ref)


@router.put(
    "/settings",
    response_model=BoardSettings,
    summary="Настройки симуляции табло (например, недоступность 503)",
)
def update_board_settings(settings: BoardSettings) -> BoardSettings:
    store.board_settings = settings
    return store.board_settings
