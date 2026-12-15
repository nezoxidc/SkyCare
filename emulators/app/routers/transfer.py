from __future__ import annotations

from typing import Optional

from fastapi import APIRouter, Query

from app.schemas import (
    DispatchTransferRequest,
    TransferOrder,
    TransferOrderStatus,
    TransferPassenger,
    TransferSettings,
    UpdateTransferStatusRequest,
)
from app.store import store

router = APIRouter(prefix="/api/transfer", tags=["3. Служба трансфера / такси"])


@router.post(
    "/dispatch",
    response_model=TransferOrder,
    summary="Отправить список пассажиров диспетчеру трансфера",
    description="Принимает список пассажиров и маршрут, автоматически подбирает тип транспорта (такси/минивэн/микроавтобус/автобус) и назначает подачу.",
)
def dispatch_transfer(req: DispatchTransferRequest) -> TransferOrder:
    return store.dispatch_transfer(req)


@router.get(
    "/orders",
    response_model=list[TransferOrder],
    summary="Список заявок на подачу транспорта",
)
def list_transfers(
    status: Optional[TransferOrderStatus] = Query(default=None),
    flight_number: Optional[str] = Query(default=None),
) -> list[TransferOrder]:
    return store.list_transfers(status=status, flight_number=flight_number)


@router.get(
    "/orders/{order_id}",
    response_model=TransferOrder,
    summary="Получить детали заявки и список пассажиров",
)
def get_transfer(order_id: str) -> TransferOrder:
    return store.get_transfer(order_id)


@router.post(
    "/orders/{order_id}/passengers",
    response_model=TransferOrder,
    summary="Добавить пассажира в существующую заявку",
    description="Если вместимость текущего автомобиля превышена, диспетчер автоматически переназначает более вместительный транспорт.",
)
def add_passenger(order_id: str, passenger: TransferPassenger) -> TransferOrder:
    return store.add_passenger_to_transfer(order_id, passenger)


@router.patch(
    "/orders/{order_id}/status",
    response_model=TransferOrder,
    summary="Обновить статус подачи транспорта",
)
def update_status(order_id: str, req: UpdateTransferStatusRequest) -> TransferOrder:
    return store.update_transfer_status(order_id, req.status)


@router.delete(
    "/orders/{order_id}",
    response_model=TransferOrder,
    summary="Отменить заявку на трансфер",
)
def cancel_transfer(order_id: str) -> TransferOrder:
    return store.cancel_transfer(order_id)


@router.put(
    "/settings",
    response_model=TransferSettings,
    summary="Настройки симуляции трансфера (нет машин / недоступность 503)",
)
def update_transfer_settings(settings: TransferSettings) -> TransferSettings:
    store.transfer_settings = settings
    return store.transfer_settings
