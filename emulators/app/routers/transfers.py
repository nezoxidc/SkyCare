from __future__ import annotations

import threading
from typing import Any, Literal

from fastapi import APIRouter, Query
from pydantic import BaseModel, Field

from app.store import DomainError
from app.time_utils import now_msk_naive

router = APIRouter(prefix="/api/transfers", tags=["Трансферы (API)"])

TransferDirection = Literal["to_hotel", "to_airport"]
TransferStatus = Literal["scheduled", "boarding", "departed", "completed", "cancelled"]
_ACTIVE_TRANSFER_STATUSES = ("scheduled", "boarding")


class TransferCreateRequest(BaseModel):
    id: str | None = None
    airport_iata: str = Field(default="LED", min_length=2, max_length=5, examples=["LED"])
    direction: TransferDirection = "to_hotel"
    departure_location: str = Field(default="", examples=["Пулково, Терминал 1 (Выход 3)"])
    arrival_location: str = Field(default="", examples=["Отель «Аэро Плаза»"])
    departure_time: str = Field(default="01:00", examples=["01:00"])
    vehicle_number: str = Field(..., min_length=1, examples=["Т999ТТ78"])
    capacity: int = Field(default=18, ge=0, examples=[12])
    status: TransferStatus = "scheduled"


class TransferUpdateRequest(BaseModel):
    airport_iata: str | None = Field(default=None, min_length=2, max_length=5)
    direction: TransferDirection | None = None
    departure_location: str | None = None
    arrival_location: str | None = None
    departure_time: str | None = None
    vehicle_number: str | None = Field(default=None, min_length=1)
    capacity: int | None = Field(default=None, ge=0)
    status: TransferStatus | None = None


class TransferSettingsRequest(BaseModel):
    simulate_unavailable: bool = False


class TransferAssignmentRequest(BaseModel):
    transfer_id: str | None = None
    airport_iata: str | None = None
    direction: TransferDirection | None = None
    passenger_name: str = Field(..., min_length=1, examples=["IVANOV IVAN"])
    flight_number: str | None = Field(default=None, examples=["S71042"])
    pnr: str | None = Field(default=None, examples=["ABC123"])


def _initial_transfers() -> list[dict[str, Any]]:
    return [
        {
            "id": "TR-01",
            "airport_iata": "LED",
            "direction": "to_hotel",
            "departure_location": "Пулково, Терминал 1 (Выход 3)",
            "arrival_location": "Отель «Аэро Плаза»",
            "departure_time": "00:30",
            "vehicle_number": "А101АА78",
            "capacity": 18,
            "assigned_count": 0,
            "status": "scheduled",
        },
        {
            "id": "TR-02",
            "airport_iata": "LED",
            "direction": "to_airport",
            "departure_location": "Отель «Аэро Плаза»",
            "arrival_location": "Пулково, Терминал 1",
            "departure_time": "06:00",
            "vehicle_number": "А202АА78",
            "capacity": 18,
            "assigned_count": 0,
            "status": "scheduled",
        },
        {
            "id": "TR-03",
            "airport_iata": "DME",
            "direction": "to_hotel",
            "departure_location": "Домодедово, Сектор B (Остановка 4)",
            "arrival_location": "Отель «Домодедово Эйр»",
            "departure_time": "01:00",
            "vehicle_number": "В303ВВ77",
            "capacity": 20,
            "assigned_count": 0,
            "status": "scheduled",
        },
        {
            "id": "TR-04",
            "airport_iata": "OVB",
            "direction": "to_hotel",
            "departure_location": "Толмачёво, Терминал C",
            "arrival_location": "Отель «Скайпорт Отель»",
            "departure_time": "01:30",
            "vehicle_number": "Е404ЕЕ54",
            "capacity": 16,
            "assigned_count": 0,
            "status": "scheduled",
        },
    ]


class TransferStore:
    """In-memory synthetic transfer shuttles emulator store (zero database access)."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self.transfers: list[dict[str, Any]] = []
        self.assignments: list[dict[str, Any]] = []
        self.simulate_unavailable: bool = False
        self._transfer_seq: int = 0
        self._assignment_seq: int = 0
        self.reset()

    def reset(self) -> None:
        with self._lock:
            self.transfers = _initial_transfers()
            self.assignments = []
            self.simulate_unavailable = False
            self._transfer_seq = len(self.transfers)
            self._assignment_seq = 0

    @staticmethod
    def _serialize_transfer(transfer: dict[str, Any]) -> dict[str, Any]:
        capacity = int(transfer["capacity"])
        assigned = int(transfer["assigned_count"])
        return {
            **transfer,
            "capacity": capacity,
            "assigned_count": assigned,
            "free_seats": max(0, capacity - assigned),
        }

    def snapshot(
        self,
        airport_iata: str | None = None,
        direction: str | None = None,
    ) -> dict[str, Any]:
        with self._lock:
            iata = airport_iata.strip().upper() if airport_iata else None
            dir_filter = direction.strip() if direction else None
            transfers = [
                self._serialize_transfer(t)
                for t in self.transfers
                if (not iata or t["airport_iata"] == iata)
                and (not dir_filter or t["direction"] == dir_filter)
            ]
            assignments = [
                dict(a)
                for a in self.assignments
                if (not iata or a.get("airport_iata") == iata)
                and (not dir_filter or a.get("direction") == dir_filter)
            ]
            return {
                "simulate_unavailable": self.simulate_unavailable,
                "transfers": transfers,
                "assignments": assignments,
            }

    def _find_transfer(self, transfer_id: str) -> dict[str, Any] | None:
        for t in self.transfers:
            if t["id"] == transfer_id:
                return t
        return None

    def create_transfer(self, req: TransferCreateRequest) -> dict[str, Any]:
        with self._lock:
            iata = req.airport_iata.strip().upper()
            if req.id:
                transfer_id = req.id.strip()
                if self._find_transfer(transfer_id) is not None:
                    raise DomainError(409, "TRANSFER_ALREADY_EXISTS", f"Трансфер {transfer_id} уже существует")
            else:
                self._transfer_seq += 1
                transfer_id = f"TR-{self._transfer_seq:02d}"
                while self._find_transfer(transfer_id) is not None:
                    self._transfer_seq += 1
                    transfer_id = f"TR-{self._transfer_seq:02d}"

            default_dep = f"Аэропорт {iata}, Терминал" if req.direction == "to_hotel" else "Отель-партнёр"
            default_arr = "Отель-партнёр" if req.direction == "to_hotel" else f"Аэропорт {iata}, Терминал"
            transfer = {
                "id": transfer_id,
                "airport_iata": iata,
                "direction": req.direction,
                "departure_location": req.departure_location.strip() or default_dep,
                "arrival_location": req.arrival_location.strip() or default_arr,
                "departure_time": req.departure_time.strip() or "01:00",
                "vehicle_number": req.vehicle_number.strip(),
                "capacity": req.capacity,
                "assigned_count": 0,
                "status": req.status,
            }
            self.transfers.append(transfer)
            return self._serialize_transfer(transfer)

    def update_transfer(self, transfer_id: str, req: TransferUpdateRequest) -> dict[str, Any]:
        with self._lock:
            transfer = self._find_transfer(transfer_id)
            if transfer is None:
                raise DomainError(404, "TRANSFER_NOT_FOUND", f"Трансфер {transfer_id} не найден")
            data = req.model_dump(exclude_unset=True)
            for field, value in data.items():
                if value is None:
                    continue
                if field == "airport_iata":
                    transfer[field] = value.strip().upper()
                elif isinstance(value, str):
                    transfer[field] = value.strip()
                else:
                    transfer[field] = value
            return self._serialize_transfer(transfer)

    @staticmethod
    def _is_eligible(transfer: dict[str, Any]) -> bool:
        return (
            transfer["status"] in _ACTIVE_TRANSFER_STATUSES
            and (int(transfer["capacity"]) - int(transfer["assigned_count"])) > 0
        )

    def create_assignment(self, req: TransferAssignmentRequest) -> dict[str, Any]:
        with self._lock:
            if self.simulate_unavailable:
                raise DomainError(
                    503,
                    "TRANSFER_API_UNAVAILABLE",
                    "API службы трансферов временно недоступен (симуляция 503)",
                )

            selected: dict[str, Any] | None = None
            if req.transfer_id:
                target = self._find_transfer(req.transfer_id.strip())
                if target is None:
                    raise DomainError(404, "TRANSFER_NOT_FOUND", f"Трансфер {req.transfer_id} не найден")
                if self._is_eligible(target):
                    selected = target
            else:
                iata = req.airport_iata.strip().upper() if req.airport_iata else None
                dir_filter = req.direction
                if iata and any(t["airport_iata"] == iata for t in self.transfers):
                    candidates = [t for t in self.transfers if t["airport_iata"] == iata]
                else:
                    candidates = list(self.transfers)
                if dir_filter:
                    candidates = [t for t in candidates if t["direction"] == dir_filter]
                for t in candidates:
                    if self._is_eligible(t):
                        selected = t
                        break

            if selected is None:
                raise DomainError(
                    409,
                    "NO_SEATS_AVAILABLE",
                    "Нет свободных мест в доступных шаттлах",
                )

            selected["assigned_count"] += 1
            self._assignment_seq += 1
            assignment_id = f"TRN-{self._assignment_seq:04d}"
            route = f"{selected['departure_location']} → {selected['arrival_location']}"
            record = {
                "assignment_id": assignment_id,
                "transfer_id": selected["id"],
                "airport_iata": selected["airport_iata"],
                "vehicle_number": selected["vehicle_number"],
                "departure_location": selected["departure_location"],
                "arrival_location": selected["arrival_location"],
                "route": route,
                "departure_time": selected["departure_time"],
                "direction": selected["direction"],
                "passenger_name": req.passenger_name.strip(),
                "flight_number": req.flight_number.strip() if req.flight_number else None,
                "pnr": req.pnr.strip().upper() if req.pnr else None,
                "status": "assigned",
                "created_at": now_msk_naive().isoformat(timespec="seconds"),
            }
            self.assignments.insert(0, record)
            return dict(record)

    def cancel_assignment(self, assignment_id: str) -> dict[str, Any]:
        with self._lock:
            target = next((a for a in self.assignments if a["assignment_id"] == assignment_id), None)
            if target is None:
                raise DomainError(404, "ASSIGNMENT_NOT_FOUND", f"Назначение трансфера {assignment_id} не найдено")
            if target["status"] == "assigned":
                target["status"] = "cancelled"
                transfer = self._find_transfer(target["transfer_id"])
                if transfer is not None:
                    transfer["assigned_count"] = max(0, int(transfer["assigned_count"]) - 1)
            return dict(target)


transfer_store = TransferStore()


@router.get("", summary="Список трансферных шаттлов и назначений пассажиров")
def list_transfers(
    airport_iata: str | None = Query(default=None, description="Фильтр по коду аэропорта (LED, DME, OVB)"),
    direction: TransferDirection | None = Query(default=None, description="Направление: to_hotel | to_airport"),
) -> dict[str, Any]:
    return transfer_store.snapshot(airport_iata=airport_iata, direction=direction)


@router.post("", summary="Добавить синтетический трансферный шаттл")
def create_transfer(req: TransferCreateRequest) -> dict[str, Any]:
    return transfer_store.create_transfer(req)


@router.put("/settings", summary="Настройки симуляции сбоя API трансферов")
def update_transfer_settings(req: TransferSettingsRequest) -> dict[str, bool]:
    transfer_store.simulate_unavailable = req.simulate_unavailable
    return {"simulate_unavailable": transfer_store.simulate_unavailable}


@router.patch("/{transfer_id}", summary="Обновить параметры трансферного шаттла")
def update_transfer(transfer_id: str, req: TransferUpdateRequest) -> dict[str, Any]:
    return transfer_store.update_transfer(transfer_id, req)


@router.post("/assignments", summary="Записать пассажира на трансферный шаттл")
def create_assignment(req: TransferAssignmentRequest) -> dict[str, Any]:
    return transfer_store.create_assignment(req)


@router.post("/assignments/{assignment_id}/cancel", summary="Отменить запись на трансфер и освободить место")
def cancel_assignment(assignment_id: str) -> dict[str, Any]:
    return transfer_store.cancel_assignment(assignment_id)
