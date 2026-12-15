from __future__ import annotations

import asyncio
import json
import os
import random
import statistics
import time
from collections import Counter
from datetime import datetime
from pathlib import Path
from typing import Any

import httpx
from fastapi import APIRouter
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from app.store import DomainError

router = APIRouter(prefix="/api/dcs", tags=["4. Поставщик данных DCS (S7)"])

BASE_DIR = Path(__file__).resolve().parent.parent.parent
GEN_DIR = BASE_DIR / "generated"
DEFAULT_BACKEND_URL = os.getenv("SKYCARE_BACKEND_URL", "http://127.0.0.1:8080").rstrip("/")
DEFAULT_API_KEY = os.getenv("SKYCARE_DCS_API_KEY", "skycare-dcs-demo-key")
FRONTEND_PORT = os.getenv("FRONTEND_PORT", "8082").strip()


class GenerateDatasetRequest(BaseModel):
    passengers: int = Field(default=100_000, ge=100, le=200_000)
    days: int = Field(default=90, ge=2, le=180)
    flights_per_day: int = Field(default=100, ge=1, le=300)
    checkins_days: int = Field(default=2, ge=1, le=5)
    pax_per_flight: int = Field(default=200, ge=1, le=300)
    seed: int | None = None


class PushFlightsRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    airline_token: str | None = None
    limit: int = Field(default=1000, ge=1, le=10_000)


class StreamStartRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    interval_sec: float = Field(default=3.0, ge=0.1, le=60.0)
    jitter_sec: float = Field(default=1.0, ge=0.0, le=15.0)
    max_events: int = Field(default=0, ge=0)


class SendOneRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    custom_payload: dict[str, Any] | None = None


class LoadTestRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    count: int = Field(default=500, ge=1, le=20_000)
    concurrency: int = Field(default=12, ge=1, le=50)


class DcsStreamState:
    def __init__(self) -> None:
        self.running: bool = False
        self.task: asyncio.Task | None = None
        self.target_url: str = DEFAULT_BACKEND_URL
        self.api_key: str = DEFAULT_API_KEY
        self.interval_sec: float = 3.0
        self.jitter_sec: float = 1.0
        self.cursor: int = 0
        self.sent_total: int = 0
        self.accepted: int = 0
        self.duplicates: int = 0
        self.errors: int = 0
        self.last_event: dict[str, Any] | None = None
        self.last_response: dict[str, Any] | None = None
        self.last_sent_at: str | None = None
        self._check_ins_cache: list[dict[str, Any]] | None = None

    def load_check_ins(self) -> list[dict[str, Any]]:
        if self._check_ins_cache is None:
            p = GEN_DIR / "check_ins.json"
            if not p.exists():
                raise DomainError(
                    404,
                    "DATASET_NOT_GENERATED",
                    "Датасет S7 ещё не сгенерирован. Нажмите «Сгенерировать датасет» или вызовите POST /api/dcs/dataset/generate",
                )
            self._check_ins_cache = json.loads(p.read_text(encoding="utf-8"))
        return self._check_ins_cache

    def invalidate_cache(self) -> None:
        self._check_ins_cache = None
        self.cursor = 0

    def metadata(self) -> dict[str, Any] | None:
        p = GEN_DIR / "metadata.json"
        if not p.exists():
            return None
        return json.loads(p.read_text(encoding="utf-8"))

    def snapshot(self) -> dict[str, Any]:
        return {
            "running": self.running,
            "target_url": self.target_url,
            "interval_sec": self.interval_sec,
            "jitter_sec": self.jitter_sec,
            "cursor": self.cursor,
            "sent_total": self.sent_total,
            "accepted": self.accepted,
            "duplicates": self.duplicates,
            "errors": self.errors,
            "last_sent_at": self.last_sent_at,
            "last_response": self.last_response,
            "dataset": self.metadata(),
            "frontend_port": FRONTEND_PORT,
        }


dcs_state = DcsStreamState()


async def _post_checkin(client: httpx.AsyncClient, target_url: str, api_key: str, payload: dict[str, Any]) -> dict[str, Any]:
    t0 = time.perf_counter()
    try:
        r = await client.post(
            f"{target_url.rstrip('/')}/api/v1/integrations/dcs/check-ins",
            json=payload,
            headers={"X-Api-Key": api_key, "Content-Type": "application/json"},
        )
        ms = round((time.perf_counter() - t0) * 1000, 1)
        body = r.json() if r.content else None
        dcs_state.sent_total += 1
        dcs_state.last_event = payload
        dcs_state.last_sent_at = datetime.now().isoformat(timespec="seconds")
        if r.status_code == 200:
            dcs_state.accepted += 1
        elif r.status_code == 409:
            dcs_state.duplicates += 1
        else:
            dcs_state.errors += 1
        result = {"http_status": r.status_code, "duration_ms": ms, "event_id": payload.get("event_id"), "body": body}
        dcs_state.last_response = result
        return result
    except Exception as exc:
        dcs_state.sent_total += 1
        dcs_state.errors += 1
        result = {"http_status": 0, "error": str(exc), "event_id": payload.get("event_id")}
        dcs_state.last_response = result
        return result


async def _stream_worker(max_events: int) -> None:
    items = dcs_state.load_check_ins()
    sent_in_run = 0
    async with httpx.AsyncClient(timeout=15.0, trust_env=False) as client:
        while dcs_state.running and dcs_state.cursor < len(items):
            if max_events > 0 and sent_in_run >= max_events:
                break
            item = items[dcs_state.cursor]
            dcs_state.cursor += 1
            await _post_checkin(client, dcs_state.target_url, dcs_state.api_key, item)
            sent_in_run += 1
            delay = max(0.05, dcs_state.interval_sec + random.uniform(-dcs_state.jitter_sec, dcs_state.jitter_sec))
            await asyncio.sleep(delay)
    dcs_state.running = False


@router.get("/status", summary="Статус датасета S7 и фонового потока отправок")
def dcs_status() -> dict[str, Any]:
    return dcs_state.snapshot()


@router.get("/backend-snapshot", summary="Живая сводка из PostgreSQL SkyCare Backend (статистика + последние регистрации)")
async def backend_snapshot(
    target_url: str | None = None,
    api_key: str | None = None,
    limit: int = 8,
) -> dict[str, Any]:
    base = (target_url or dcs_state.target_url or DEFAULT_BACKEND_URL).rstrip("/")
    key = api_key or dcs_state.api_key or DEFAULT_API_KEY
    headers = {"X-Api-Key": key}
    try:
        async with httpx.AsyncClient(timeout=5.0, trust_env=False) as client:
            r_stats = await client.get(f"{base}/api/v1/integrations/dcs/stats", headers=headers)
            r_stats.raise_for_status()
            r_list = await client.get(f"{base}/api/v1/integrations/dcs/check-ins", params={"limit": limit}, headers=headers)
            r_list.raise_for_status()
        return {"connected": True, "target_url": base, "stats": r_stats.json(), "recent": r_list.json()}
    except Exception as exc:
        return {"connected": False, "target_url": base, "error": str(exc), "stats": None, "recent": []}


@router.post("/dataset/generate", summary="Сгенерировать реалистичный датасет S7 (100к пассажиров, 9к рейсов, 40к регистраций)")
async def generate_dataset(req: GenerateDatasetRequest) -> dict[str, Any]:
    from scripts.generate_s7_dataset import generate_all

    actual_seed = req.seed if req.seed is not None else (int(time.time() * 10) % 89999 + 10000)
    meta = await asyncio.to_thread(
        generate_all,
        GEN_DIR,
        req.passengers,
        req.days,
        req.flights_per_day,
        req.checkins_days,
        req.pax_per_flight,
        actual_seed,
    )
    dcs_state.invalidate_cache()
    return {"status": "generated", "seed": actual_seed, "dataset": meta}


@router.get("/dataset/flights", summary="Получить сгенерированные рейсы (для импорта сотрудником авиакомпании)")
def dataset_flights(limit: int = 200) -> dict[str, Any]:
    p = GEN_DIR / "flights.json"
    if not p.exists():
        raise DomainError(404, "DATASET_NOT_GENERATED", "Сначала сгенерируйте датасет (POST /api/dcs/dataset/generate)")
    all_flights = json.loads(p.read_text(encoding="utf-8"))
    safe_limit = max(1, min(limit, 5000))
    return {
        "total": len(all_flights),
        "returned": min(len(all_flights), safe_limit),
        "flights": all_flights[:safe_limit],
    }


@router.get("/dataset/flights.json", summary="Скачать файл flights.json для загрузки сотрудником авиакомпании")
def download_flights_json() -> FileResponse:
    p = GEN_DIR / "flights.json"
    if not p.exists():
        raise DomainError(404, "DATASET_NOT_GENERATED", "Сначала сгенерируйте датасет (POST /api/dcs/dataset/generate)")
    return FileResponse(p, media_type="application/json", filename="flights.json")


@router.post("/push/flights", summary="Загрузить расписание рейсов в SkyCare (требуется токен сотрудника авиакомпании)")
async def push_flights(req: PushFlightsRequest) -> dict[str, Any]:
    if not req.airline_token:
        raise DomainError(
            403,
            "AIRLINE_STAFF_REQUIRED",
            "По архитектуре SkyCare (C4/C2) загружать рейсы может исключительно сотрудник авиакомпании (роль airline_staff). Используйте кабинет авиакомпании на http://localhost:8082/ или передайте airline_token.",
        )
    p = GEN_DIR / "flights.json"
    if not p.exists():
        raise DomainError(404, "DATASET_NOT_GENERATED", "Сначала сгенерируйте датасет (POST /api/dcs/dataset/generate)")
    flights = json.loads(p.read_text(encoding="utf-8"))[: req.limit]
    saved = 0
    t0 = time.perf_counter()
    async with httpx.AsyncClient(timeout=30.0, trust_env=False) as client:
        for i in range(0, len(flights), 500):
            chunk = flights[i : i + 500]
            r = await client.post(
                f"{req.target_url.rstrip('/')}/api/v1/flights/import",
                json={"flights": chunk},
                headers={"Authorization": f"Bearer {req.airline_token}", "Content-Type": "application/json"},
            )
            if r.status_code != 200:
                raise DomainError(r.status_code, "BACKEND_ERROR", f"SkyCare Backend вернул HTTP {r.status_code}: {r.text[:300]}")
            saved += r.json().get("imported_count", len(chunk))

    return {
        "status": "imported",
        "flights_sent": saved,
        "elapsed_sec": round(time.perf_counter() - t0, 2),
    }


@router.post("/stream/start", summary="Запустить фоновый поток регистраций в SkyCare Backend")
async def start_stream(req: StreamStartRequest) -> dict[str, Any]:
    dcs_state.load_check_ins()
    if dcs_state.running:
        return {"status": "already_running", **dcs_state.snapshot()}
    dcs_state.target_url = req.target_url.rstrip("/")
    dcs_state.api_key = req.api_key
    dcs_state.interval_sec = req.interval_sec
    dcs_state.jitter_sec = req.jitter_sec
    dcs_state.running = True
    dcs_state.task = asyncio.create_task(_stream_worker(req.max_events))
    return {"status": "started", **dcs_state.snapshot()}


@router.post("/stream/stop", summary="Остановить фоновый поток регистраций")
async def stop_stream() -> dict[str, Any]:
    dcs_state.running = False
    if dcs_state.task and not dcs_state.task.done():
        dcs_state.task.cancel()
    return {"status": "stopped", **dcs_state.snapshot()}


@router.post("/send-one", summary="Отправить одну регистрацию (следующую из датасета или произвольный JSON)")
async def send_one(req: SendOneRequest) -> dict[str, Any]:
    if req.custom_payload is not None:
        payload = req.custom_payload
    else:
        items = dcs_state.load_check_ins()
        if dcs_state.cursor >= len(items):
            dcs_state.cursor = 0
        payload = items[dcs_state.cursor]
        dcs_state.cursor += 1
    async with httpx.AsyncClient(timeout=15.0, trust_env=False) as client:
        res = await _post_checkin(client, req.target_url, req.api_key, payload)
    return {"sent_payload": payload, "result": res}


@router.post("/send-duplicate", summary="Повторно отправить последнее событие для проверки 409 DUPLICATE_CHECK_IN")
async def send_duplicate(req: SendOneRequest) -> dict[str, Any]:
    if dcs_state.last_event is None:
        raise DomainError(400, "NO_PREVIOUS_EVENT", "Сначала отправьте хотя бы одно событие через /api/dcs/send-one")
    async with httpx.AsyncClient(timeout=15.0, trust_env=False) as client:
        res = await _post_checkin(client, req.target_url, req.api_key, dcs_state.last_event)
    return {"sent_payload": dcs_state.last_event, "result": res}


@router.post("/load-test", summary="Ускоренный нагрузочный прогон (проверка 20 000 регистраций/сутки)")
async def load_test(req: LoadTestRequest) -> dict[str, Any]:
    items = dcs_state.load_check_ins()
    start_idx = dcs_state.cursor
    slice_items = items[start_idx : start_idx + req.count]
    if not slice_items:
        dcs_state.cursor = 0
        slice_items = items[: req.count]
    dcs_state.cursor += len(slice_items)

    sem = asyncio.Semaphore(req.concurrency)
    latencies: list[float] = []
    statuses: Counter[str] = Counter()
    started = time.perf_counter()

    async with httpx.AsyncClient(timeout=30.0, trust_env=False, limits=httpx.Limits(max_connections=req.concurrency * 2)) as client:
        async def worker(p: dict[str, Any]) -> None:
            async with sem:
                t0 = time.perf_counter()
                try:
                    r = await client.post(
                        f"{req.target_url.rstrip('/')}/api/v1/integrations/dcs/check-ins",
                        json=p,
                        headers={"X-Api-Key": req.api_key, "Content-Type": "application/json"},
                    )
                    statuses[str(r.status_code)] += 1
                    latencies.append((time.perf_counter() - t0) * 1000)
                except Exception as exc:
                    statuses[f"ERR:{type(exc).__name__}"] += 1

        await asyncio.gather(*(worker(x) for x in slice_items))

    dcs_state.sent_total += len(slice_items)
    dcs_state.accepted += statuses.get("200", 0)
    dcs_state.duplicates += statuses.get("409", 0)
    dcs_state.errors += sum(v for k, v in statuses.items() if k not in ("200", "409"))
    dcs_state.last_sent_at = datetime.now().isoformat(timespec="seconds")

    elapsed = time.perf_counter() - started
    latencies.sort()
    n = len(latencies)
    rps = len(slice_items) / elapsed if elapsed > 0 else 0
    return {
        "sent": len(slice_items),
        "elapsed_sec": round(elapsed, 2),
        "throughput_rps": round(rps, 1),
        "projected_per_day": int(rps * 86400),
        "status_codes": dict(statuses),
        "latency_ms": {
            "avg": round(statistics.mean(latencies), 2) if n else 0,
            "p50": round(latencies[int(n * 0.50)], 2) if n else 0,
            "p95": round(latencies[int(n * 0.95)], 2) if n else 0,
            "p99": round(latencies[int(n * 0.99)], 2) if n else 0,
        },
    }
