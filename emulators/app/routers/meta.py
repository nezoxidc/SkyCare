from __future__ import annotations

from typing import Any, Optional

from fastapi import APIRouter, Query

from app.schemas import DELAY_REASON_LABELS, RequestLogEntry
from app.store import DEMO_DATE, store

router = APIRouter(tags=["Служебные"])


@router.get("/health", summary="Проверка работоспособности эмуляторов")
def health() -> dict[str, Any]:
    return {
        "status": "ok",
        "service": "skycare-emulators",
        "version": "1.0.0",
        "emulators": {
            "board": {"available": not store.board_settings.simulate_unavailable},
            "pms": {
                "available": not store.pms_settings.simulate_unavailable,
                "force_no_quota": store.pms_settings.force_no_quota,
            },
            "transfer": {
                "available": not store.transfer_settings.simulate_unavailable,
                "simulate_no_vehicles": store.transfer_settings.simulate_no_vehicles,
            },
        },
    }


@router.get("/api/admin/state", summary="Снимок состояния всех эмуляторов для веб-панели", include_in_schema=False)
def admin_state() -> dict[str, Any]:
    """Используется веб-панелью, чтобы отображать состояние даже при симуляции 503 и не засорять журнал HTTP."""
    with store._lock:
        flights = sorted(
            store._flights.values(),
            key=lambda x: (x.flight_date, x.scheduled_departure, x.flight_id),
        )
        hotels = [store._hotel_to_schema(h) for h in store._hotels.values()]
        bookings = sorted(store._bookings.values(), key=lambda b: b.created_at, reverse=True)
        transfers = sorted(store._transfers.values(), key=lambda o: o.created_at, reverse=True)
        logs = list(store._logs)[:100]
        return {
            "demo_date": str(DEMO_DATE),
            "reason_labels": {k.value: v for k, v in DELAY_REASON_LABELS.items()},
            "board": {
                "flights": [f.model_dump(mode="json") for f in flights],
                "settings": store.board_settings.model_dump(mode="json"),
            },
            "pms": {
                "hotels": [h.model_dump(mode="json") for h in hotels],
                "bookings": [b.model_dump(mode="json") for b in bookings],
                "settings": store.pms_settings.model_dump(mode="json"),
            },
            "transfer": {
                "orders": [t.model_dump(mode="json") for t in transfers],
                "settings": store.transfer_settings.model_dump(mode="json"),
            },
            "logs": [entry.model_dump(mode="json") for entry in logs],
        }


@router.get("/api/logs", response_model=list[RequestLogEntry], summary="Журнал входящих HTTP-запросов к эмуляторам")
def list_logs(
    system: Optional[str] = Query(default=None, description="Фильтр: board | pms | transfer"),
    limit: int = Query(default=100, ge=1, le=200),
) -> list[RequestLogEntry]:
    return store.list_logs(system=system, limit=limit)


@router.delete("/api/logs", summary="Очистить журнал HTTP-запросов")
def clear_logs() -> dict[str, str]:
    store.clear_logs()
    return {"status": "cleared"}


@router.post("/api/reset", summary="Сбросить все эмуляторы в исходное демо-состояние")
def reset_all() -> dict[str, str]:
    store.reset()
    store.clear_logs()
    return {"status": "reset"}
