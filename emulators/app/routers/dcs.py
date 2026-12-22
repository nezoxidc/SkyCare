from __future__ import annotations

import asyncio
import json
import os
import random
import statistics
import time
from collections import Counter
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any

import httpx
from fastapi import APIRouter
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from app.rolling_pool import (
    DEFAULT_CHECKIN_OPEN_HOURS,
    DEFAULT_COOLDOWN_MINUTES,
    DEFAULT_FLIGHTS_PER_DAY,
    DEFAULT_HORIZON_HOURS,
    DEFAULT_POOL_SIZE,
    DEFAULT_RATE_PER_SEC,
    DEFAULT_TARGET_LOAD_PCT,
    RollingPoolManager,
    rolling_worker,
    run_rolling_burst,
    run_rolling_tick,
)
from app.store import DomainError
from app.time_utils import now_msk_naive, parse_msk_naive

router = APIRouter(prefix="/api/dcs", tags=["Поставщик данных DCS (S7)"])

BASE_DIR = Path(__file__).resolve().parent.parent.parent
GEN_DIR = BASE_DIR / "generated"
DEFAULT_BACKEND_URL = os.getenv("SKYCARE_BACKEND_URL", "http://127.0.0.1:8080").rstrip("/")
DEFAULT_API_KEY = os.getenv("SKYCARE_DCS_API_KEY", "skycare-dcs-demo-key")


def _resolve_target_url(raw: str | None) -> str:
    val = (raw or "").strip().rstrip("/")
    return val or dcs_state.target_url or DEFAULT_BACKEND_URL


def _resolve_api_key(raw: str | None) -> str:
    val = (raw or "").strip()
    return val or dcs_state.api_key or DEFAULT_API_KEY


class GenerateDatasetRequest(BaseModel):
    passengers: int = Field(default=100_000, ge=100, le=200_000)
    days: int = Field(default=90, ge=2, le=180)
    flights_per_day: int = Field(default=100, ge=1, le=300)
    checkins_window_hours: int = Field(default=48, ge=1, le=72)
    checkins_days: int = Field(default=1, ge=1, le=5)
    pax_per_flight: int = Field(default=200, ge=1, le=300)
    seed: int | None = None


class PushFlightsRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    limit: int = Field(default=1000, ge=1, le=10_000)


class StreamStartRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    interval_sec: float = Field(default=3.0, ge=0.05, le=60.0)
    jitter_sec: float = Field(default=1.0, ge=0.0, le=15.0)
    batch_size: int = Field(default=1, ge=1, le=50)
    order_mode: str = Field(default="nearest_first")  # nearest_first | strict_nearest | random
    unique_only: bool = Field(default=True)
    max_events: int = Field(default=0, ge=0)


class SendOneRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    order_mode: str = Field(default="nearest_first")
    unique_only: bool = Field(default=True)
    custom_payload: dict[str, Any] | None = None


class LoadTestRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    count: int = Field(default=500, ge=1, le=20_000)
    concurrency: int = Field(default=12, ge=1, le=50)
    order_mode: str = Field(default="nearest_first")
    unique_only: bool = Field(default=True)


class DcsStreamState:
    def __init__(self) -> None:
        self.running: bool = False
        self.task: asyncio.Task | None = None
        self.target_url: str = DEFAULT_BACKEND_URL
        self.api_key: str = DEFAULT_API_KEY
        self.interval_sec: float = 3.0
        self.jitter_sec: float = 1.0
        self.batch_size: int = 1
        self.order_mode: str = "nearest_first"
        self.unique_only: bool = True
        self.cursor: int = 0
        self.sent_total: int = 0
        self.accepted: int = 0
        self.duplicates: int = 0
        self.errors: int = 0
        self.last_event: dict[str, Any] | None = None
        self.last_response: dict[str, Any] | None = None
        self.last_sent_at: str | None = None
        self._check_ins_cache: list[dict[str, Any]] | None = None
        self._flight_sched_map: dict[tuple[str, str], str] = {}
        self._ordered_queue: list[dict[str, Any]] | None = None
        self._ordered_mode: str | None = None
        self._sent_event_ids: set[str] = set()
        self._sent_pax_keys: set[str] = set()

    def _pax_key(self, item: dict[str, Any]) -> str:
        pax = item.get("passenger") if isinstance(item.get("passenger"), dict) else {}
        ext = pax.get("external_id") or pax.get("document_number") or item.get("phone") or item.get("full_name") or ""
        return str(ext).strip().upper()

    def _sched_of(self, item: dict[str, Any]) -> str:
        if item.get("scheduled_departure"):
            return str(item["scheduled_departure"])
        key = (str(item.get("flight_number") or ""), str(item.get("flight_date") or ""))
        return self._flight_sched_map.get(key, f"{item.get('flight_date', '9999-12-31')}T23:59:59")

    def load_check_ins(self) -> list[dict[str, Any]]:
        if self._check_ins_cache is None:
            p = GEN_DIR / "check_ins.json"
            if not p.exists():
                raise DomainError(
                    404,
                    "DATASET_NOT_GENERATED",
                    "Датасет ещё не сгенерирован. Нажмите «Сгенерировать датасет».",
                )
            self._check_ins_cache = json.loads(p.read_text(encoding="utf-8"))
            fp = GEN_DIR / "flights.json"
            self._flight_sched_map = {}
            if fp.exists():
                for fl in json.loads(fp.read_text(encoding="utf-8")):
                    self._flight_sched_map[(str(fl.get("flight_number") or ""), str(fl.get("flight_date") or ""))] = str(
                        fl.get("scheduled_departure") or ""
                    )
            self._ordered_queue = None
            self._ordered_mode = None
        return self._check_ins_cache

    def _ensure_queue(self, order_mode: str) -> list[dict[str, Any]]:
        mode = order_mode if order_mode in ("nearest_first", "strict_nearest", "random") else "nearest_first"
        items = self.load_check_ins()
        if self._ordered_queue is not None and self._ordered_mode == mode:
            return self._ordered_queue

        # Оставляем ещё не отправленные события и перестраиваем порядок по выбранному режиму (МСК)
        pending = [it for it in items if str(it.get("event_id") or "") not in self._sent_event_ids]
        now_dt = now_msk_naive()

        if mode in ("nearest_first", "strict_nearest"):
            win_end = now_dt + timedelta(hours=12)
            upcoming_in_window: list[tuple[datetime, dict[str, Any]]] = []
            upcoming_later: list[tuple[datetime | None, dict[str, Any]]] = []
            for it in pending:
                try:
                    dt = parse_msk_naive(self._sched_of(it))
                except Exception:
                    dt = None
                if dt is None:
                    upcoming_later.append((None, it))
                elif dt > now_dt:
                    if dt <= win_end:
                        upcoming_in_window.append((dt, it))
                    else:
                        upcoming_later.append((dt, it))

            if upcoming_in_window or upcoming_later:
                if mode == "strict_nearest":
                    upcoming_in_window.sort(key=lambda pair: (pair[0], str(pair[1].get("sequence_number") or "")))
                    upcoming_later.sort(
                        key=lambda pair: (pair[0] or datetime.max, str(pair[1].get("sequence_number") or ""))
                    )
                    pending = [pair[1] for pair in upcoming_in_window] + [pair[1] for pair in upcoming_later]
                else:
                    # nearest_first: приоритезируем ближайшие вылеты в 12-часовом окне (МСК) с естественным разбросом
                    def _score_bucket(bucket: list[tuple[datetime | None, dict[str, Any]]]) -> list[dict[str, Any]]:
                        scored: list[tuple[float, dict[str, Any]]] = []
                        for dt, it in bucket:
                            mins = max(1.0, (dt - now_dt).total_seconds() / 60.0) if dt is not None else 360.0
                            scored.append((mins + random.expovariate(1.0 / 70.0), it))
                        scored.sort(key=lambda pair: pair[0])
                        return [pair[1] for pair in scored]

                    pending = _score_bucket(upcoming_in_window) + _score_bucket(upcoming_later)
            elif mode == "strict_nearest":
                pending.sort(key=lambda it: (self._sched_of(it), str(it.get("sequence_number") or "")))
        else:
            random.shuffle(pending)

        self._ordered_queue = pending
        self._ordered_mode = mode
        self.cursor = 0
        return self._ordered_queue

    def next_unique_items(self, count: int, order_mode: str, unique_only: bool = True) -> list[dict[str, Any]]:
        queue = self._ensure_queue(order_mode)
        picked: list[dict[str, Any]] = []
        while self.cursor < len(queue) and len(picked) < count:
            item = queue[self.cursor]
            self.cursor += 1
            ev_id = str(item.get("event_id") or "")
            pax_key = self._pax_key(item)
            if unique_only:
                if ev_id in self._sent_event_ids:
                    continue
                if pax_key and pax_key in self._sent_pax_keys:
                    continue
            self._sent_event_ids.add(ev_id)
            if pax_key:
                self._sent_pax_keys.add(pax_key)
            picked.append(item)
        return picked

    def remaining_unique(self) -> int:
        if self._check_ins_cache is None:
            meta = self.metadata()
            total = int(meta.get("check_ins_count", 0)) if meta else 0
            return max(0, total - len(self._sent_event_ids))
        if self._ordered_queue is not None:
            return max(0, len(self._ordered_queue) - self.cursor)
        return max(0, len(self._check_ins_cache) - len(self._sent_event_ids))

    def invalidate_cache(self) -> None:
        self._check_ins_cache = None
        self._ordered_queue = None
        self._ordered_mode = None
        self._sent_event_ids.clear()
        self._sent_pax_keys.clear()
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
            "batch_size": self.batch_size,
            "order_mode": self.order_mode,
            "unique_only": self.unique_only,
            "cursor": self.cursor,
            "sent_total": self.sent_total,
            "accepted": self.accepted,
            "duplicates": self.duplicates,
            "errors": self.errors,
            "remaining_unique": self.remaining_unique(),
            "last_sent_at": self.last_sent_at,
            "last_response": self.last_response,
            "dataset": self.metadata(),
        }


dcs_state = DcsStreamState()
rolling_pool = RollingPoolManager(GEN_DIR)


class RollingStartRequest(BaseModel):
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    pool_size: int = Field(default=DEFAULT_POOL_SIZE, ge=100, le=200_000)
    flights_per_day: int = Field(default=DEFAULT_FLIGHTS_PER_DAY, ge=1, le=300)
    horizon_hours: int = Field(default=DEFAULT_HORIZON_HOURS, ge=6, le=2160)
    checkin_open_hours: int = Field(default=DEFAULT_CHECKIN_OPEN_HOURS, ge=1, le=168)
    target_load_pct: int = Field(default=DEFAULT_TARGET_LOAD_PCT, ge=10, le=100)
    cooldown_minutes: int = Field(default=DEFAULT_COOLDOWN_MINUTES, ge=0, le=1440)
    rate_per_sec: float | None = Field(default=None, ge=0.1, le=50.0)
    interval_sec: float | None = Field(default=None, ge=0.05, le=60.0)
    batch_size: int | None = Field(default=None, ge=1, le=50)


class RollingRateRequest(BaseModel):
    rate_per_sec: float = Field(ge=0.1, le=50.0)


class RollingBurstRequest(BaseModel):
    count: int = Field(default=500, ge=1, le=5000)
    target_url: str = Field(default_factory=lambda: DEFAULT_BACKEND_URL)
    api_key: str = Field(default_factory=lambda: DEFAULT_API_KEY)
    concurrency: int = Field(default=20, ge=1, le=50)


def _apply_rolling_pacing(pool: RollingPoolManager, req: RollingStartRequest) -> None:
    if req.rate_per_sec is not None:
        pool.set_rate(req.rate_per_sec)
    elif req.interval_sec is not None or req.batch_size is not None:
        interval = req.interval_sec if req.interval_sec is not None else pool.interval_sec
        batch = req.batch_size if req.batch_size is not None else pool.batch_size
        pool.interval_sec = interval
        pool.batch_size = batch
        pool.rate_per_sec = round(max(0.1, min(50.0, batch / interval)), 2)
    else:
        pool.set_rate(pool.rate_per_sec or DEFAULT_RATE_PER_SEC)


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
        dcs_state.last_sent_at = now_msk_naive().isoformat(timespec="seconds")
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
    dcs_state.load_check_ins()
    sent_in_run = 0
    async with httpx.AsyncClient(timeout=15.0, trust_env=False) as client:
        while dcs_state.running:
            want = dcs_state.batch_size
            if max_events > 0:
                left = max_events - sent_in_run
                if left <= 0:
                    break
                want = min(want, left)
            batch = dcs_state.next_unique_items(want, dcs_state.order_mode, dcs_state.unique_only)
            if not batch:
                break
            if len(batch) == 1:
                await _post_checkin(client, dcs_state.target_url, dcs_state.api_key, batch[0])
            else:
                await asyncio.gather(
                    *(_post_checkin(client, dcs_state.target_url, dcs_state.api_key, item) for item in batch)
                )
            sent_in_run += len(batch)
            delay = max(0.05, dcs_state.interval_sec + random.uniform(-dcs_state.jitter_sec, dcs_state.jitter_sec))
            await asyncio.sleep(delay)
    dcs_state.running = False


@router.get("/status", summary="Статус датасета S7 и фонового потока отправок")
def dcs_status() -> dict[str, Any]:
    return dcs_state.snapshot()


@router.get("/backend-snapshot", summary="Живая сводка через HTTP API SkyCare Backend (статистика + последние регистрации)")
async def backend_snapshot(
    target_url: str | None = None,
    api_key: str | None = None,
    limit: int = 8,
) -> dict[str, Any]:
    base = _resolve_target_url(target_url)
    key = _resolve_api_key(api_key)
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


@router.post("/dataset/generate", summary="Сгенерировать реалистичный датасет S7 (100к пассажиров, 9к рейсов, ~38к регистраций)")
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
        req.checkins_window_hours,
    )
    dcs_state.invalidate_cache()
    return {"status": "generated", "seed": actual_seed, "dataset": meta}


@router.get("/dataset/flights", summary="Получить сгенерированные рейсы из датасета DCS")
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


@router.get("/dataset/flights.json", summary="Скачать файл flights.json (расписание рейсов DCS)")
def download_flights_json() -> FileResponse:
    p = GEN_DIR / "flights.json"
    if not p.exists():
        raise DomainError(404, "DATASET_NOT_GENERATED", "Сначала сгенерируйте датасет (POST /api/dcs/dataset/generate)")
    return FileResponse(p, media_type="application/json", filename="flights.json")


@router.post("/push/flights", summary="Отправить расписание рейсов в SkyCare по X-Api-Key")
async def push_flights(req: PushFlightsRequest) -> dict[str, Any]:
    p = GEN_DIR / "flights.json"
    if not p.exists():
        raise DomainError(404, "DATASET_NOT_GENERATED", "Сначала сгенерируйте датасет (POST /api/dcs/dataset/generate)")
    all_flights = json.loads(p.read_text(encoding="utf-8"))
    now_dt = now_msk_naive()
    upcoming_flights: list[dict[str, Any]] = []
    for fl in all_flights:
        raw_dep = fl.get("scheduled_departure")
        if not raw_dep:
            upcoming_flights.append(fl)
            continue
        try:
            if parse_msk_naive(str(raw_dep)) > now_dt:
                upcoming_flights.append(fl)
        except Exception:
            upcoming_flights.append(fl)
    flights = (upcoming_flights if upcoming_flights else all_flights)[: req.limit]
    base = _resolve_target_url(req.target_url)
    key = _resolve_api_key(req.api_key)
    saved = 0
    t0 = time.perf_counter()
    async with httpx.AsyncClient(timeout=30.0, trust_env=False) as client:
        for i in range(0, len(flights), 500):
            chunk = flights[i : i + 500]
            r = await client.post(
                f"{base}/api/v1/flights/import",
                json={"flights": chunk},
                headers={"X-Api-Key": key, "Content-Type": "application/json"},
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
    if dcs_state.remaining_unique() <= 0 and req.unique_only:
        raise DomainError(
            409,
            "DATASET_EXHAUSTED",
            "Все уникальные регистрации датасета уже отправлены. Нажмите «Сгенерировать датасет» для новой партии.",
        )
    dcs_state.target_url = _resolve_target_url(req.target_url)
    dcs_state.api_key = _resolve_api_key(req.api_key)
    dcs_state.interval_sec = req.interval_sec
    dcs_state.jitter_sec = req.jitter_sec
    dcs_state.batch_size = req.batch_size
    dcs_state.order_mode = req.order_mode
    dcs_state.unique_only = req.unique_only
    dcs_state.running = True
    dcs_state.task = asyncio.create_task(_stream_worker(req.max_events))
    return {"status": "started", **dcs_state.snapshot()}


@router.post("/stream/stop", summary="Остановить фоновый поток регистраций")
async def stop_stream() -> dict[str, Any]:
    dcs_state.running = False
    if dcs_state.task and not dcs_state.task.done():
        dcs_state.task.cancel()
    return {"status": "stopped", **dcs_state.snapshot()}


@router.post("/send-one", summary="Отправить одну регистрацию (следующую уникальную из датасета или произвольный JSON)")
async def send_one(req: SendOneRequest) -> dict[str, Any]:
    if req.custom_payload is not None:
        payload = req.custom_payload
    else:
        picked = dcs_state.next_unique_items(1, req.order_mode, req.unique_only)
        if not picked:
            raise DomainError(
                409,
                "DATASET_EXHAUSTED",
                "Все уникальные регистрации датасета уже отправлены. Нажмите «Сгенерировать датасет» для новой партии.",
            )
        payload = picked[0]
    async with httpx.AsyncClient(timeout=15.0, trust_env=False) as client:
        res = await _post_checkin(client, _resolve_target_url(req.target_url), _resolve_api_key(req.api_key), payload)
    return {"sent_payload": payload, "result": res}


@router.post("/send-duplicate", summary="Повторно отправить последнее событие для проверки 409 DUPLICATE_CHECK_IN")
async def send_duplicate(req: SendOneRequest) -> dict[str, Any]:
    if dcs_state.last_event is None:
        raise DomainError(400, "NO_PREVIOUS_EVENT", "Сначала отправьте хотя бы одно событие через /api/dcs/send-one")
    async with httpx.AsyncClient(timeout=15.0, trust_env=False) as client:
        res = await _post_checkin(client, _resolve_target_url(req.target_url), _resolve_api_key(req.api_key), dcs_state.last_event)
    return {"sent_payload": dcs_state.last_event, "result": res}


@router.post("/load-test", summary="Ускоренный нагрузочный прогон уникальных регистраций")
async def load_test(req: LoadTestRequest) -> dict[str, Any]:
    slice_items = dcs_state.next_unique_items(req.count, req.order_mode, req.unique_only)
    if not slice_items:
        raise DomainError(
            409,
            "DATASET_EXHAUSTED",
            "Все уникальные регистрации датасета уже отправлены. Нажмите «Сгенерировать датасет» для новой партии.",
        )

    sem = asyncio.Semaphore(req.concurrency)
    latencies: list[float] = []
    statuses: Counter[str] = Counter()
    started = time.perf_counter()

    base = _resolve_target_url(req.target_url)
    key = _resolve_api_key(req.api_key)
    async with httpx.AsyncClient(timeout=30.0, trust_env=False, limits=httpx.Limits(max_connections=req.concurrency * 2)) as client:
        async def worker(p: dict[str, Any]) -> None:
            async with sem:
                t0 = time.perf_counter()
                try:
                    r = await client.post(
                        f"{base}/api/v1/integrations/dcs/check-ins",
                        json=p,
                        headers={"X-Api-Key": key, "Content-Type": "application/json"},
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
    dcs_state.last_sent_at = now_msk_naive().isoformat(timespec="seconds")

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


@router.get("/rolling/status", summary="Статус скользящего пула пассажиров (42 500 уникальных, расписание 90 дн)")
def rolling_status() -> dict[str, Any]:
    return rolling_pool.snapshot()


@router.post("/rolling/start", summary="Запустить бесперебойный скользящий поток рейсов и регистраций")
async def rolling_start(req: RollingStartRequest) -> dict[str, Any]:
    if rolling_pool.running:
        return {"status": "already_running", **rolling_pool.snapshot()}
    rolling_pool.target_url = _resolve_target_url(req.target_url)
    rolling_pool.api_key = _resolve_api_key(req.api_key)
    rolling_pool.pool_size = req.pool_size
    rolling_pool.flights_per_day = req.flights_per_day
    rolling_pool.horizon_hours = req.horizon_hours
    rolling_pool.checkin_open_hours = min(req.checkin_open_hours, req.horizon_hours)
    rolling_pool.target_load_pct = req.target_load_pct
    rolling_pool.cooldown_minutes = req.cooldown_minutes
    _apply_rolling_pacing(rolling_pool, req)
    rolling_pool.gen_dir = GEN_DIR
    await asyncio.to_thread(rolling_pool.ensure_pool, req.pool_size)
    rolling_pool.running = True
    rolling_pool.task = asyncio.create_task(rolling_worker(rolling_pool))
    return {"status": "started", **rolling_pool.snapshot()}


@router.post("/rolling/rate", summary="Обновить частоту скользящего потока (рег/с) — работает и при остановленном потоке")
async def rolling_set_rate(req: RollingRateRequest) -> dict[str, Any]:
    applied = rolling_pool.set_rate(req.rate_per_sec)
    return {"status": "updated", "rate_per_sec": applied, **rolling_pool.snapshot()}


@router.post("/rolling/burst", summary="Быстро добавить заданное число пассажиров вне фонового потока")
async def rolling_burst(req: RollingBurstRequest) -> dict[str, Any]:
    rolling_pool.target_url = _resolve_target_url(req.target_url)
    rolling_pool.api_key = _resolve_api_key(req.api_key)
    rolling_pool.gen_dir = GEN_DIR
    await asyncio.to_thread(rolling_pool.ensure_pool, rolling_pool.pool_size)
    limits = httpx.Limits(max_connections=max(20, req.concurrency * 2))
    async with httpx.AsyncClient(timeout=30.0, trust_env=False, limits=limits) as client:
        res = await run_rolling_burst(rolling_pool, client, req.count, req.concurrency)
    return {**res, "state": rolling_pool.snapshot()}


@router.post("/rolling/stop", summary="Остановить скользящий поток пассажиров")
async def rolling_stop() -> dict[str, Any]:
    rolling_pool.running = False
    if rolling_pool.task and not rolling_pool.task.done():
        rolling_pool.task.cancel()
    rolling_pool.save_state(force=True)
    return {"status": "stopped", **rolling_pool.snapshot()}


@router.post("/rolling/tick", summary="Выполнить один шаг скользящего пула (дозагрузка рейсов + возврат улетевших + отправка пачки)")
async def rolling_tick(req: RollingStartRequest | None = None) -> dict[str, Any]:
    if req is not None:
        rolling_pool.target_url = _resolve_target_url(req.target_url)
        rolling_pool.api_key = _resolve_api_key(req.api_key)
        rolling_pool.pool_size = req.pool_size
        rolling_pool.flights_per_day = req.flights_per_day
        rolling_pool.horizon_hours = req.horizon_hours
        rolling_pool.checkin_open_hours = min(req.checkin_open_hours, req.horizon_hours)
        rolling_pool.target_load_pct = req.target_load_pct
        rolling_pool.cooldown_minutes = req.cooldown_minutes
        _apply_rolling_pacing(rolling_pool, req)
    rolling_pool.gen_dir = GEN_DIR
    async with httpx.AsyncClient(timeout=30.0, trust_env=False) as client:
        res = await run_rolling_tick(rolling_pool, client)
    return {**res, "state": rolling_pool.snapshot()}
