from __future__ import annotations

from typing import Any, Optional

from fastapi import APIRouter, Query

from app.routers.dcs import dcs_state
from app.routers.notifications import notif_store
from app.schemas import RequestLogEntry
from app.store import store

router = APIRouter(tags=["Служебные"])


@router.get("/health", summary="Проверка работоспособности эмуляторов")
def health() -> dict[str, Any]:
    return {
        "status": "ok",
        "service": "skycare-emulators",
        "version": "1.2.0",
        "emulators": {
            "dcs": {"running": dcs_state.running},
            "notifications": {"available": not notif_store.simulate_unavailable},
        },
    }


@router.get("/api/admin/state", summary="Снимок состояния эмуляторов для веб-панели", include_in_schema=False)
def admin_state() -> dict[str, Any]:
    logs = store.list_logs(limit=100)
    return {
        "logs": [entry.model_dump(mode="json") for entry in logs],
    }


@router.get("/api/logs", response_model=list[RequestLogEntry], summary="Журнал входящих HTTP-запросов")
def list_logs(
    system: Optional[str] = Query(default=None, description="Фильтр: dcs | notifications"),
    limit: int = Query(default=100, ge=1, le=200),
) -> list[RequestLogEntry]:
    return store.list_logs(system=system, limit=limit)


@router.delete("/api/logs", summary="Очистить журнал HTTP-запросов")
def clear_logs() -> dict[str, str]:
    store.clear_logs()
    return {"status": "cleared"}


@router.post("/api/reset", summary="Сбросить журнал и уведомления")
def reset_all() -> dict[str, str]:
    store.reset()
    notif_store.reset()
    return {"status": "reset"}
