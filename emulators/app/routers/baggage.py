from __future__ import annotations

import threading
from typing import Any, Literal

from fastapi import APIRouter, Query
from pydantic import BaseModel, Field

from app.store import DomainError
from app.time_utils import now_msk_naive

router = APIRouter(prefix="/api/baggage", tags=["Камера хранения / Багаж (API)"])

CellAdminStatus = Literal["available", "maintenance"]


class CellCreateRequest(BaseModel):
    id: str | None = None
    cell_number: str = Field(..., min_length=1, examples=["Z-99"])
    airport_iata: str = Field(default="LED", min_length=2, max_length=5, examples=["LED"])
    location: str = Field(default="", examples=["Пулково, Терминал 1, Зал А"])
    max_weight_kg: float = Field(default=30.0, gt=0, examples=[45.0])
    status: CellAdminStatus = "available"


class CellUpdateRequest(BaseModel):
    cell_number: str | None = Field(default=None, min_length=1)
    airport_iata: str | None = Field(default=None, min_length=2, max_length=5)
    location: str | None = None
    max_weight_kg: float | None = Field(default=None, gt=0)
    status: CellAdminStatus | None = None


class BaggageSettingsRequest(BaseModel):
    simulate_unavailable: bool = False


class BaggageStoreRequest(BaseModel):
    cell_id: str | None = None
    airport_iata: str | None = None
    passenger_name: str = Field(..., min_length=1, examples=["IVANOV IVAN"])
    flight_number: str | None = Field(default=None, examples=["S71042"])
    pnr: str | None = Field(default=None, examples=["ABC123"])
    baggage_tag: str | None = Field(default=None, examples=["S7-BAG-0001"])
    weight_kg: float | None = Field(default=None, gt=0, examples=[18.0])
    baggage_type: str | None = Field(default="checked", examples=["checked"])


def _initial_cells() -> list[dict[str, Any]]:
    return [
        {
            "id": "CELL-01",
            "cell_number": "A-01",
            "airport_iata": "LED",
            "location": "Пулково, Терминал 1, Зал А",
            "max_weight_kg": 30.0,
            "status": "available",
            "occupant_name": None,
            "baggage_tag": None,
        },
        {
            "id": "CELL-02",
            "cell_number": "A-02",
            "airport_iata": "LED",
            "location": "Пулково, Терминал 1, Зал А",
            "max_weight_kg": 30.0,
            "status": "available",
            "occupant_name": None,
            "baggage_tag": None,
        },
        {
            "id": "CELL-03",
            "cell_number": "A-03",
            "airport_iata": "LED",
            "location": "Пулково, Терминал 1, Зал А",
            "max_weight_kg": 35.0,
            "status": "available",
            "occupant_name": None,
            "baggage_tag": None,
        },
        {
            "id": "CELL-04",
            "cell_number": "B-01",
            "airport_iata": "DME",
            "location": "Домодедово, Сектор B, Уровень -1",
            "max_weight_kg": 35.0,
            "status": "available",
            "occupant_name": None,
            "baggage_tag": None,
        },
        {
            "id": "CELL-05",
            "cell_number": "B-02",
            "airport_iata": "DME",
            "location": "Домодедово, Сектор B, Уровень -1",
            "max_weight_kg": 40.0,
            "status": "available",
            "occupant_name": None,
            "baggage_tag": None,
        },
        {
            "id": "CELL-06",
            "cell_number": "C-01",
            "airport_iata": "OVB",
            "location": "Толмачёво, Терминал C, Секция 1",
            "max_weight_kg": 30.0,
            "status": "available",
            "occupant_name": None,
            "baggage_tag": None,
        },
    ]


class BaggageStore:
    """In-memory synthetic baggage storage locker emulator store (zero database access)."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self.cells: list[dict[str, Any]] = []
        self.stored_items: list[dict[str, Any]] = []
        self.simulate_unavailable: bool = False
        self._cell_seq: int = 0
        self._storage_seq: int = 0
        self.reset()

    def reset(self) -> None:
        with self._lock:
            self.cells = _initial_cells()
            self.stored_items = []
            self.simulate_unavailable = False
            self._cell_seq = len(self.cells)
            self._storage_seq = 0

    def snapshot(self, airport_iata: str | None = None) -> dict[str, Any]:
        with self._lock:
            iata = airport_iata.strip().upper() if airport_iata else None
            cells = [
                dict(c)
                for c in self.cells
                if not iata or c["airport_iata"] == iata
            ]
            items = [
                dict(it)
                for it in self.stored_items
                if not iata or it.get("airport_iata") == iata
            ]
            return {
                "simulate_unavailable": self.simulate_unavailable,
                "cells": cells,
                "stored_items": items,
            }

    def _find_cell(self, cell_id: str) -> dict[str, Any] | None:
        for c in self.cells:
            if c["id"] == cell_id:
                return c
        return None

    def create_cell(self, req: CellCreateRequest) -> dict[str, Any]:
        with self._lock:
            iata = req.airport_iata.strip().upper()
            if req.id:
                cell_id = req.id.strip()
                if self._find_cell(cell_id) is not None:
                    raise DomainError(409, "CELL_ALREADY_EXISTS", f"Ячейка {cell_id} уже существует")
            else:
                self._cell_seq += 1
                cell_id = f"CELL-{self._cell_seq:02d}"
                while self._find_cell(cell_id) is not None:
                    self._cell_seq += 1
                    cell_id = f"CELL-{self._cell_seq:02d}"

            location = req.location.strip() or f"Камера хранения ({iata})"
            cell = {
                "id": cell_id,
                "cell_number": req.cell_number.strip(),
                "airport_iata": iata,
                "location": location,
                "max_weight_kg": float(req.max_weight_kg),
                "status": req.status,
                "occupant_name": None,
                "baggage_tag": None,
            }
            self.cells.append(cell)
            return dict(cell)

    def update_cell(self, cell_id: str, req: CellUpdateRequest) -> dict[str, Any]:
        with self._lock:
            cell = self._find_cell(cell_id)
            if cell is None:
                raise DomainError(404, "CELL_NOT_FOUND", f"Ячейка {cell_id} не найдена")
            data = req.model_dump(exclude_unset=True)
            if "status" in data and data["status"] is not None and cell["status"] == "occupied":
                raise DomainError(
                    409,
                    "CELL_OCCUPIED",
                    f"Ячейка {cell_id} занята; сначала освободите багаж",
                )
            for field, value in data.items():
                if value is None:
                    continue
                if field == "airport_iata":
                    cell[field] = value.strip().upper()
                elif field == "max_weight_kg":
                    cell[field] = float(value)
                elif isinstance(value, str):
                    cell[field] = value.strip()
                else:
                    cell[field] = value
            return dict(cell)

    @staticmethod
    def _fits_cell(cell: dict[str, Any], weight_kg: float | None) -> bool:
        if cell["status"] != "available":
            return False
        if weight_kg is not None and float(cell["max_weight_kg"]) < float(weight_kg):
            return False
        return True

    def store_baggage(self, req: BaggageStoreRequest) -> dict[str, Any]:
        with self._lock:
            if self.simulate_unavailable:
                raise DomainError(
                    503,
                    "BAGGAGE_API_UNAVAILABLE",
                    "API камеры хранения временно недоступен (симуляция 503)",
                )

            selected: dict[str, Any] | None = None
            if req.cell_id:
                target = self._find_cell(req.cell_id.strip())
                if target is None:
                    raise DomainError(404, "CELL_NOT_FOUND", f"Ячейка {req.cell_id} не найдена")
                if self._fits_cell(target, req.weight_kg):
                    selected = target
            else:
                iata = req.airport_iata.strip().upper() if req.airport_iata else None
                if iata and any(c["airport_iata"] == iata for c in self.cells):
                    candidates = [c for c in self.cells if c["airport_iata"] == iata]
                else:
                    candidates = list(self.cells)
                for c in candidates:
                    if self._fits_cell(c, req.weight_kg):
                        selected = c
                        break

            if selected is None:
                raise DomainError(
                    409,
                    "NO_CELLS_AVAILABLE",
                    "Нет свободных ячеек камеры хранения подходящей вместимости",
                )

            self._storage_seq += 1
            storage_id = f"LCK-{self._storage_seq:04d}"
            tag = (req.baggage_tag or "").strip() or f"S7-BAG-{self._storage_seq:04d}"
            weight = float(req.weight_kg) if req.weight_kg is not None else 15.0
            baggage_type = (req.baggage_type or "").strip() or "checked"
            passenger_name = req.passenger_name.strip()
            checked_in_at = now_msk_naive().isoformat(timespec="seconds")

            selected["status"] = "occupied"
            selected["occupant_name"] = passenger_name
            selected["baggage_tag"] = tag

            record = {
                "storage_id": storage_id,
                "cell_id": selected["id"],
                "cell_number": selected["cell_number"],
                "airport_iata": selected["airport_iata"],
                "location": selected["location"],
                "baggage_tag": tag,
                "weight_kg": weight,
                "baggage_type": baggage_type,
                "passenger_name": passenger_name,
                "flight_number": req.flight_number.strip() if req.flight_number else None,
                "pnr": req.pnr.strip().upper() if req.pnr else None,
                "status": "stored",
                "checked_in_at": checked_in_at,
            }
            self.stored_items.insert(0, record)
            return dict(record)

    def release_baggage(self, storage_id: str) -> dict[str, Any]:
        with self._lock:
            target = next((it for it in self.stored_items if it["storage_id"] == storage_id), None)
            if target is None:
                raise DomainError(404, "STORAGE_NOT_FOUND", f"Запись хранения {storage_id} не найдена")
            if target["status"] == "stored":
                target["status"] = "returned"
                target["released_at"] = now_msk_naive().isoformat(timespec="seconds")
                cell = self._find_cell(target["cell_id"])
                if cell is not None and cell["status"] == "occupied":
                    cell["status"] = "available"
                    cell["occupant_name"] = None
                    cell["baggage_tag"] = None
            return dict(target)


baggage_store = BaggageStore()


@router.get("/cells", summary="Список ячеек камеры хранения и принятого багажа")
def list_cells(
    airport_iata: str | None = Query(default=None, description="Фильтр по коду аэропорта (LED, DME, OVB)"),
) -> dict[str, Any]:
    return baggage_store.snapshot(airport_iata=airport_iata)


@router.post("/cells", summary="Добавить синтетическую ячейку камеры хранения")
def create_cell(req: CellCreateRequest) -> dict[str, Any]:
    return baggage_store.create_cell(req)


@router.put("/settings", summary="Настройки симуляции сбоя API камеры хранения")
def update_baggage_settings(req: BaggageSettingsRequest) -> dict[str, bool]:
    baggage_store.simulate_unavailable = req.simulate_unavailable
    return {"simulate_unavailable": baggage_store.simulate_unavailable}


@router.patch("/cells/{cell_id}", summary="Обновить параметры ячейки камеры хранения")
def update_cell(cell_id: str, req: CellUpdateRequest) -> dict[str, Any]:
    return baggage_store.update_cell(cell_id, req)


@router.post("/store", summary="Принять багаж пассажира в камеру хранения")
def store_baggage(req: BaggageStoreRequest) -> dict[str, Any]:
    return baggage_store.store_baggage(req)


@router.post("/store/{storage_id}/release", summary="Выдать багаж и освободить ячейку")
def release_baggage(storage_id: str) -> dict[str, Any]:
    return baggage_store.release_baggage(storage_id)
