from __future__ import annotations

from typing import Any, Optional

from fastapi import APIRouter, Query

from app.routers.baggage import baggage_store
from app.routers.dcs import dcs_state
from app.routers.hotels import hotel_store
from app.routers.notifications import notif_store
from app.routers.transfers import transfer_store
from app.schemas import RequestLogEntry
from app.store import store

router = APIRouter(tags=["Служебные"])


@router.get("/health", summary="Проверка работоспособности эмуляторов")
def health() -> dict[str, Any]:
    return {
        "status": "ok",
        "service": "skycare-emulators",
        "version": "1.4.0",
        "emulators": {
            "dcs": {"running": dcs_state.running},
            "hotels": {
                "available": not hotel_store.simulate_unavailable,
                "hotels_count": len(hotel_store.hotels),
            },
            "transfers": {
                "available": not transfer_store.simulate_unavailable,
                "transfers_count": len(transfer_store.transfers),
            },
            "baggage": {
                "available": not baggage_store.simulate_unavailable,
                "cells_count": len(baggage_store.cells),
            },
            "notifications": {"available": not notif_store.simulate_unavailable},
        },
    }


@router.get("/api/admin/state", summary="Снимок состояния эмуляторов для веб-панели", include_in_schema=False)
def admin_state() -> dict[str, Any]:
    logs = store.list_logs(limit=100)
    return {
        "logs": [entry.model_dump(mode="json") for entry in logs],
        "hotels": hotel_store.snapshot(),
        "transfers": transfer_store.snapshot(),
        "baggage": baggage_store.snapshot(),
        "notifications": {
            "simulate_unavailable": notif_store.simulate_unavailable,
            "count": len(notif_store.items),
            "items": notif_store.items,
        },
    }


@router.get("/api/logs", response_model=list[RequestLogEntry], summary="Журнал входящих HTTP-запросов")
def list_logs(
    system: Optional[str] = Query(
        default=None,
        description="Фильтр: dcs | hotels | transfers | baggage | notifications",
    ),
    limit: int = Query(default=100, ge=1, le=200),
) -> list[RequestLogEntry]:
    return store.list_logs(system=system, limit=limit)


@router.delete("/api/logs", summary="Очистить журнал HTTP-запросов")
def clear_logs() -> dict[str, str]:
    store.clear_logs()
    return {"status": "cleared"}


@router.post("/api/reset", summary="Сбросить журнал, уведомления и состояние партнёрских эмуляторов")
def reset_all() -> dict[str, str]:
    store.reset()
    notif_store.reset()
    hotel_store.reset()
    transfer_store.reset()
    baggage_store.reset()
    return {"status": "reset"}
