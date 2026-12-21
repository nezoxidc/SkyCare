from __future__ import annotations

import asyncio
import json
import math
import os
import random
import time
from collections import deque
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any

import httpx

from app.time_utils import now_msk_naive, parse_msk_naive
from scripts.generate_s7_dataset import (
    AIRCRAFT_POOL,
    PNR_CHARS,
    S7_ROUTES,
    SEAT_LETTERS,
    format_bcbp,
    generate_passengers,
)

DEFAULT_POOL_SIZE = 30_000
DEFAULT_FLIGHTS_PER_DAY = 100
DEFAULT_HORIZON_HOURS = 48
DEFAULT_CHECKIN_OPEN_HOURS = 48
DEFAULT_TARGET_LOAD_PCT = 92
DEFAULT_COOLDOWN_MINUTES = 120
DEFAULT_RATE_PER_SEC = 5.0
NEAREST_BUCKET_HOURS = 12
NEAREST_PROBABILITY = 0.70
RECENT_EVENTS_LIMIT = 25
TOP_FLIGHTS_LIMIT = 10
RATE_WINDOW_SEC = 10.0


def compute_pacing(rate_per_sec: float) -> tuple[float, int]:
    """Переводит целевую частоту (рег/с) в пару (interval_sec, batch_size)."""
    rate = max(0.1, min(50.0, float(rate_per_sec)))
    if rate <= 2.0:
        batch_size = 1
        interval_sec = round(1.0 / rate, 4)
    else:
        batch_size = min(20, max(2, math.ceil(rate / 2.0)))
        interval_sec = round(batch_size / rate, 4)
    return interval_sec, batch_size


def _random_pnr(rng: random.Random) -> str:
    return "".join(rng.choices(PNR_CHARS, k=6))


def _flight_key(fl: dict[str, Any]) -> tuple[str, str, str]:
    return (
        str(fl.get("flight_number") or ""),
        str(fl.get("flight_date") or ""),
        str(fl.get("scheduled_departure") or ""),
    )


@dataclass
class ActiveFlight:
    flight: dict[str, Any]
    sched_dt: datetime
    capacity: int
    target_pax: int
    taken_seats: set[str] = field(default_factory=set)
    assigned_pax: list[int] = field(default_factory=list)
    seq_counter: int = 0
    pushed_to_backend: bool = False

    def seat_available(self) -> int:
        return max(0, self.target_pax - len(self.assigned_pax))

    def allocate_seat(self, rng: random.Random) -> str:
        max_rows = max(1, (self.capacity + len(SEAT_LETTERS) - 1) // len(SEAT_LETTERS))
        for _ in range(12):
            seat = f"{rng.randint(1, max_rows)}{rng.choice(SEAT_LETTERS)}"
            if seat not in self.taken_seats:
                self.taken_seats.add(seat)
                return seat
        for row in range(1, max_rows + 4):
            for letter in SEAT_LETTERS:
                seat = f"{row}{letter}"
                if seat not in self.taken_seats:
                    self.taken_seats.add(seat)
                    return seat
        seat = f"{max_rows + 5}A"
        self.taken_seats.add(seat)
        return seat


class RollingPoolManager:
    """
    Скользящий пул уникальных пассажиров (по умолчанию 30 000):
    - автоматически поддерживает окно предстоящих рейсов на horizon_hours (48 ч) по МСК;
    - заполняет ближайшие рейсы (в окне открытия регистрации checkin_open_hours) до target_load_pct;
    - после вылета рейса (+ cooldown_minutes на случай задержки) возвращает пассажиров
      в конец FIFO-очереди free_pax и назначает их повторно с новыми event_id, PNR, местом и BCBP.
    """

    def __init__(self, gen_dir: Path, rng: random.Random | None = None) -> None:
        self.gen_dir = gen_dir
        self.rng = rng or random.Random()
        self.pool_size: int = DEFAULT_POOL_SIZE
        self.flights_per_day: int = DEFAULT_FLIGHTS_PER_DAY
        self.horizon_hours: int = DEFAULT_HORIZON_HOURS
        self.checkin_open_hours: int = DEFAULT_CHECKIN_OPEN_HOURS
        self.target_load_pct: int = DEFAULT_TARGET_LOAD_PCT
        self.cooldown_minutes: int = DEFAULT_COOLDOWN_MINUTES
        self.rate_per_sec: float = DEFAULT_RATE_PER_SEC
        self.interval_sec, self.batch_size = compute_pacing(self.rate_per_sec)
        self.target_url: str = os.getenv("SKYCARE_BACKEND_URL", "http://127.0.0.1:8080").rstrip("/")
        self.api_key: str = os.getenv("SKYCARE_DCS_API_KEY", "skycare-dcs-demo-key")

        self.running: bool = False
        self.task: asyncio.Task | None = None

        self.passengers: list[dict[str, Any]] = []
        self.free_pax: deque[int] = deque()
        self.busy_pax: dict[int, datetime] = {}
        self.active_flights: dict[tuple[str, str, str], ActiveFlight] = {}
        self.used_pnrs_by_flight: dict[tuple[str, str, str], set[str]] = {}

        self.sent_total: int = 0
        self.accepted: int = 0
        self.duplicates: int = 0
        self.errors: int = 0
        self.recycled_total: int = 0
        self.flights_pushed_total: int = 0
        self.nearest_picked_total: int = 0
        self.future_picked_total: int = 0
        self.recent_events: deque[dict[str, Any]] = deque(maxlen=RECENT_EVENTS_LIMIT)
        self._send_timestamps: deque[float] = deque()
        self.last_tick_at: str | None = None
        self.last_error: str | None = None
        self.last_response: dict[str, Any] | None = None
        self._last_saved_ts: float = 0.0
        self._state_loaded: bool = False

    def set_rate(self, rate_per_sec: float) -> float:
        clamped = round(max(0.1, min(50.0, float(rate_per_sec))), 2)
        self.rate_per_sec = clamped
        self.interval_sec, self.batch_size = compute_pacing(clamped)
        return clamped

    def actual_rate_per_sec(self, now_mono: float | None = None) -> float:
        cur = now_mono if now_mono is not None else time.monotonic()
        cutoff = cur - RATE_WINDOW_SEC
        while self._send_timestamps and self._send_timestamps[0] < cutoff:
            self._send_timestamps.popleft()
        count = len(self._send_timestamps)
        if count == 0:
            return 0.0
        span = max(1.0, min(RATE_WINDOW_SEC, cur - self._send_timestamps[0]))
        return round(count / span, 2)

    def _record_send_event(self, event: dict[str, Any], http_status: int, sent_at: str) -> None:
        now_mono = time.monotonic()
        self._send_timestamps.append(now_mono)
        cutoff = now_mono - RATE_WINDOW_SEC
        while self._send_timestamps and self._send_timestamps[0] < cutoff:
            self._send_timestamps.popleft()
        sched_raw = str(event.get("scheduled_departure") or "")
        sched_time = sched_raw[11:16] if len(sched_raw) >= 16 else ""
        pax = event.get("passenger") if isinstance(event.get("passenger"), dict) else {}
        pax_name = (
            pax.get("full_name")
            or f"{pax.get('surname', '')} {pax.get('given_name', '')}".strip()
            or str(event.get("full_name") or "")
        )
        self.recent_events.appendleft(
            {
                "event_id": event.get("event_id"),
                "flight_number": event.get("flight_number"),
                "origin": event.get("origin"),
                "destination": event.get("destination"),
                "flight_date": event.get("flight_date"),
                "scheduled_time": sched_time,
                "bucket": event.get("bucket") or "nearest",
                "passenger_name": pax_name,
                "pnr": event.get("pnr"),
                "seat": event.get("seat"),
                "http_status": http_status,
                "sent_at": sent_at,
            }
        )

    def _passengers_path(self) -> Path:
        return self.gen_dir / "passengers.json"

    def _state_path(self) -> Path:
        return self.gen_dir / "rolling_state.json"

    def ensure_pool(self, pool_size: int = DEFAULT_POOL_SIZE) -> None:
        target = max(10, int(pool_size))
        if self.passengers and len(self.passengers) == target:
            return
        self.gen_dir.mkdir(parents=True, exist_ok=True)
        p = self._passengers_path()
        loaded: list[dict[str, Any]] | None = None
        if p.exists():
            try:
                raw = json.loads(p.read_text(encoding="utf-8"))
                if isinstance(raw, list) and len(raw) == target:
                    loaded = raw
            except Exception:
                loaded = None
        if loaded is None:
            loaded = generate_passengers(target, self.rng)
            p.write_text(json.dumps(loaded, ensure_ascii=False), encoding="utf-8")

        self.passengers = loaded
        self.pool_size = len(loaded)
        self.free_pax = deque(range(self.pool_size))
        self.busy_pax.clear()
        self.active_flights.clear()
        self.used_pnrs_by_flight.clear()
        self._state_loaded = False
        self._try_restore_state()

    def _try_restore_state(self) -> None:
        if self._state_loaded:
            return
        self._state_loaded = True
        sp = self._state_path()
        if not sp.exists():
            return
        try:
            data = json.loads(sp.read_text(encoding="utf-8"))
            if int(data.get("pool_size", -1)) != self.pool_size:
                return
            busy_raw = data.get("busy_pax") or {}
            busy: dict[int, datetime] = {}
            for k, v in busy_raw.items():
                idx = int(k)
                if 0 <= idx < self.pool_size:
                    busy[idx] = parse_msk_naive(str(v))
            self.busy_pax = busy
            busy_set = set(busy.keys())
            self.free_pax = deque(i for i in range(self.pool_size) if i not in busy_set)
            self.recycled_total = int(data.get("recycled_total", 0))
            self.flights_pushed_total = int(data.get("flights_pushed_total", 0))
            self.nearest_picked_total = int(data.get("nearest_picked_total", 0))
            self.future_picked_total = int(data.get("future_picked_total", 0))
        except Exception:
            pass

    def save_state(self, force: bool = False) -> None:
        now_t = time.monotonic()
        if not force and (now_t - self._last_saved_ts) < 20.0:
            return
        try:
            self.gen_dir.mkdir(parents=True, exist_ok=True)
            payload = {
                "pool_size": self.pool_size,
                "recycled_total": self.recycled_total,
                "flights_pushed_total": self.flights_pushed_total,
                "nearest_picked_total": self.nearest_picked_total,
                "future_picked_total": self.future_picked_total,
                "busy_pax": {str(k): v.isoformat(timespec="seconds") for k, v in self.busy_pax.items()},
            }
            self._state_path().write_text(json.dumps(payload), encoding="utf-8")
            self._last_saved_ts = now_t
        except Exception:
            pass

    def _target_for_capacity(self, capacity: int) -> int:
        pct = max(10, min(100, self.target_load_pct))
        return max(1, min(capacity, round(capacity * pct / 100.0)))

    def _build_template_flights(self, now_dt: datetime) -> list[tuple[dict[str, Any], datetime, int]]:
        start_day = now_dt.date()
        end_dt = now_dt + timedelta(hours=self.horizon_hours)
        days_needed = max(2, (end_dt.date() - start_day).days + 1)
        out: list[tuple[dict[str, Any], datetime, int]] = []
        per_day = max(1, self.flights_per_day)

        for day_offset in range(days_needed):
            d = start_day + timedelta(days=day_offset)
            for idx in range(per_day):
                origin, dest = S7_ROUTES[idx % len(S7_ROUTES)]
                aircraft, cap = AIRCRAFT_POOL[idx % len(AIRCRAFT_POOL)]
                hour = (idx * 24) // per_day
                minute = (idx * 17) % 60
                num_digits = f"{1001 + idx}"
                sched = datetime(d.year, d.month, d.day, hour, minute, 0)
                if sched <= now_dt + timedelta(minutes=5) or sched > end_dt:
                    continue
                fl = {
                    "flight_number": f"S7{num_digits}",
                    "carrier": "S7",
                    "flight_date": d.isoformat(),
                    "origin": origin,
                    "destination": dest,
                    "scheduled_departure": sched.isoformat(timespec="seconds"),
                    "actual_departure": None,
                    "aircraft_type": aircraft,
                    "capacity": cap,
                    "status": "scheduled",
                }
                out.append((fl, sched, cap))
        out.sort(key=lambda pair: (pair[1], pair[0]["flight_number"]))
        return out

    def recycle_departed(self, now_dt: datetime) -> int:
        # 1. Возвращаем в конец FIFO-очереди пассажиров, чей рейс + cooldown уже прошли
        to_release = [idx for idx, rel_dt in self.busy_pax.items() if rel_dt <= now_dt]
        if to_release:
            for idx in to_release:
                del self.busy_pax[idx]
                self.free_pax.append(idx)
            self.recycled_total += len(to_release)

        # 2. Убираем уже вылетевшие рейсы из карты активных рейсов
        expired_keys = [k for k, af in self.active_flights.items() if af.sched_dt <= now_dt]
        for k in expired_keys:
            del self.active_flights[k]
            self.used_pnrs_by_flight.pop(k, None)
        return len(to_release)

    def ensure_horizon_flights(self, now_dt: datetime) -> list[dict[str, Any]]:
        candidates = self._build_template_flights(now_dt)
        to_push: list[dict[str, Any]] = []
        for fl, sched, cap in candidates:
            key = _flight_key(fl)
            existing = self.active_flights.get(key)
            if existing is None:
                af = ActiveFlight(
                    flight=fl,
                    sched_dt=sched,
                    capacity=cap,
                    target_pax=self._target_for_capacity(cap),
                )
                self.active_flights[key] = af
                to_push.append(fl)
            elif not existing.pushed_to_backend:
                to_push.append(existing.flight)
        return to_push

    def mark_flights_pushed(self, flights: list[dict[str, Any]]) -> None:
        for fl in flights:
            af = self.active_flights.get(_flight_key(fl))
            if af is not None:
                af.pushed_to_backend = True
        self.flights_pushed_total += len(flights)

    def build_next_batch(self, count: int, now_dt: datetime | None = None) -> list[dict[str, Any]]:
        if not self.passengers:
            self.ensure_pool(self.pool_size)
        ref = now_dt or now_msk_naive()
        self.recycle_departed(ref)
        self.ensure_horizon_flights(ref)

        open_end = ref + timedelta(hours=max(1, self.checkin_open_hours))
        nearest_end = ref + timedelta(hours=NEAREST_BUCKET_HOURS)
        eligible = [
            af
            for af in self.active_flights.values()
            if af.pushed_to_backend
            and ref + timedelta(minutes=5) < af.sched_dt <= open_end
            and af.seat_available() > 0
        ]
        # Статичное распределение: 70% ближайшие (<= 12 ч), 30% будущие (12..48 ч) по МСК
        nearest_bucket = [af for af in eligible if af.sched_dt <= nearest_end]
        future_bucket = [af for af in eligible if af.sched_dt > nearest_end]
        sort_key = lambda af: (af.sched_dt, len(af.assigned_pax), af.flight["flight_number"])
        nearest_bucket.sort(key=sort_key)
        future_bucket.sort(key=sort_key)

        batch: list[dict[str, Any]] = []
        if (not nearest_bucket and not future_bucket) or not self.free_pax:
            return batch

        n_idx = 0
        f_idx = 0
        for _ in range(max(1, count)):
            if not self.free_pax:
                break
            while n_idx < len(nearest_bucket) and nearest_bucket[n_idx].seat_available() <= 0:
                n_idx += 1
            while f_idx < len(future_bucket) and future_bucket[f_idx].seat_available() <= 0:
                f_idx += 1

            has_nearest = n_idx < len(nearest_bucket)
            has_future = f_idx < len(future_bucket)
            if not has_nearest and not has_future:
                break

            if has_nearest and has_future:
                if self.rng.random() < NEAREST_PROBABILITY:
                    chosen = nearest_bucket[n_idx]
                    bucket_name = "nearest"
                else:
                    chosen = future_bucket[f_idx]
                    bucket_name = "future"
            elif has_nearest:
                chosen = nearest_bucket[n_idx]
                bucket_name = "nearest"
            else:
                chosen = future_bucket[f_idx]
                bucket_name = "future"

            if bucket_name == "nearest":
                self.nearest_picked_total += 1
            else:
                self.future_picked_total += 1

            pax_idx = self.free_pax.popleft()
            pax = self.passengers[pax_idx]
            fl = chosen.flight
            fkey = _flight_key(fl)
            used_pnrs = self.used_pnrs_by_flight.setdefault(fkey, set())
            pnr = _random_pnr(self.rng)
            while pnr in used_pnrs:
                pnr = _random_pnr(self.rng)
            used_pnrs.add(pnr)

            chosen.seq_counter += 1
            seq_num = chosen.seq_counter
            seat = chosen.allocate_seat(self.rng)
            chosen.assigned_pax.append(pax_idx)
            release_at = chosen.sched_dt + timedelta(minutes=max(0, self.cooldown_minutes))
            self.busy_pax[pax_idx] = release_at

            fnum = fl["flight_number"]
            flight_digits = fnum[2:] if len(fnum) > 2 else fnum
            julian_day = chosen.sched_dt.timetuple().tm_yday
            barcode = format_bcbp(
                pax["surname"],
                pax["given_name"],
                pnr,
                fl["origin"],
                fl["destination"],
                fl["carrier"],
                flight_digits,
                julian_day,
                seat,
                seq_num,
                phone=pax.get("phone"),
            )
            rand_tag = f"{self.rng.randint(0, 0xFFFF):04x}"
            event_id = f"RL-{flight_digits}-{fl['flight_date'].replace('-', '')}-{seq_num:04d}-{rand_tag}"
            batch.append(
                {
                    "event_id": event_id,
                    "source": "s7_dcs_rolling",
                    "flight_number": fnum,
                    "carrier": fl["carrier"],
                    "flight_date": fl["flight_date"],
                    "origin": fl["origin"],
                    "destination": fl["destination"],
                    "scheduled_departure": fl["scheduled_departure"],
                    "bucket": bucket_name,
                    "pnr": pnr,
                    "seat": seat,
                    "sequence_number": f"{seq_num:04d}",
                    "barcode": barcode,
                    "checked_in_at": ref.isoformat(timespec="seconds"),
                    "passenger": pax,
                }
            )
        return batch

    def snapshot(self, now_dt: datetime | None = None) -> dict[str, Any]:
        ref = now_dt or now_msk_naive()
        nearest_end = ref + timedelta(hours=NEAREST_BUCKET_HOURS)
        open_flights = [
            af
            for af in self.active_flights.values()
            if af.target_pax > 0
        ]
        total_seats = sum(af.target_pax for af in open_flights)
        filled_seats = sum(len(af.assigned_pax) for af in open_flights)
        avg_load = round((filled_seats / total_seats) * 100, 1) if total_seats > 0 else 0.0

        upcoming = [af for af in self.active_flights.values() if af.sched_dt > ref]
        upcoming.sort(key=lambda af: (af.sched_dt, af.flight["flight_number"]))
        top_flights: list[dict[str, Any]] = []
        for af in upcoming[:TOP_FLIGHTS_LIMIT]:
            fl = af.flight
            sched_raw = str(fl.get("scheduled_departure") or "")
            filled = len(af.assigned_pax)
            target = af.target_pax
            top_flights.append(
                {
                    "flight_number": fl.get("flight_number"),
                    "origin": fl.get("origin"),
                    "destination": fl.get("destination"),
                    "flight_date": fl.get("flight_date"),
                    "scheduled_time": sched_raw[11:16] if len(sched_raw) >= 16 else "",
                    "bucket": "nearest" if af.sched_dt <= nearest_end else "future",
                    "filled": filled,
                    "target": target,
                    "capacity": af.capacity,
                    "pct": round((filled / target) * 100, 1) if target > 0 else 0.0,
                }
            )

        nearest_prob_pct = int(round(NEAREST_PROBABILITY * 100))
        return {
            "running": self.running,
            "pool_size": self.pool_size,
            "busy_passengers": len(self.busy_pax),
            "free_passengers": len(self.free_pax),
            "recycled_total": self.recycled_total,
            "flights_per_day": self.flights_per_day,
            "horizon_hours": self.horizon_hours,
            "checkin_open_hours": self.checkin_open_hours,
            "target_load_pct": self.target_load_pct,
            "cooldown_minutes": self.cooldown_minutes,
            "rate_per_sec": self.rate_per_sec,
            "actual_rate_per_sec": self.actual_rate_per_sec(),
            "nearest_prob_pct": nearest_prob_pct,
            "future_prob_pct": 100 - nearest_prob_pct,
            "nearest_picked_total": self.nearest_picked_total,
            "future_picked_total": self.future_picked_total,
            "interval_sec": self.interval_sec,
            "batch_size": self.batch_size,
            "active_flights": len(self.active_flights),
            "flights_pushed_total": self.flights_pushed_total,
            "avg_target_fill_pct": avg_load,
            "sent_total": self.sent_total,
            "accepted": self.accepted,
            "duplicates": self.duplicates,
            "errors": self.errors,
            "last_tick_at": self.last_tick_at,
            "last_error": self.last_error,
            "last_response": self.last_response,
            "recent_events": list(self.recent_events),
            "top_flights": top_flights,
        }


async def run_rolling_tick(pool: RollingPoolManager, client: httpx.AsyncClient) -> dict[str, Any]:
    now_dt = now_msk_naive()
    pool.ensure_pool(pool.pool_size)
    recycled = pool.recycle_departed(now_dt)

    # 1. Дозагружаем новые рейсы на дальнем крае 48-часового окна
    new_flights = pool.ensure_horizon_flights(now_dt)
    pushed_now = 0
    if new_flights:
        headers = {"X-Api-Key": pool.api_key, "Content-Type": "application/json"}
        for i in range(0, len(new_flights), 500):
            chunk = new_flights[i : i + 500]
            r = await client.post(
                f"{pool.target_url}/api/v1/flights/import",
                json={"flights": chunk},
                headers=headers,
            )
            if r.status_code != 200:
                pool.last_error = f"flights/import HTTP {r.status_code}: {r.text[:200]}"
                return {"recycled": recycled, "flights_pushed": pushed_now, "check_ins_sent": 0, "error": pool.last_error}
            pool.mark_flights_pushed(chunk)
            pushed_now += len(chunk)

    # 2. Заполняем ближайшие и будущие рейсы (70% / 30%) из свободного пула
    batch = pool.build_next_batch(pool.batch_size, now_dt)
    had_error = False
    if batch:
        headers = {"X-Api-Key": pool.api_key, "Content-Type": "application/json"}

        async def _send_one(payload: dict[str, Any]) -> None:
            nonlocal had_error
            wire_payload = {k: v for k, v in payload.items() if k != "bucket"}
            sent_at = now_msk_naive().isoformat(timespec="seconds")
            try:
                r = await client.post(
                    f"{pool.target_url}/api/v1/integrations/dcs/check-ins",
                    json=wire_payload,
                    headers=headers,
                )
                pool.sent_total += 1
                if r.status_code == 200:
                    pool.accepted += 1
                elif r.status_code == 409:
                    pool.duplicates += 1
                else:
                    pool.errors += 1
                pool._record_send_event(payload, r.status_code, sent_at)
                pool.last_response = {
                    "http_status": r.status_code,
                    "event_id": payload.get("event_id"),
                    "flight_number": payload.get("flight_number"),
                }
            except Exception as exc:
                had_error = True
                pool.sent_total += 1
                pool.errors += 1
                pool._record_send_event(payload, 0, sent_at)
                pool.last_error = str(exc)

        await asyncio.gather(*(_send_one(item) for item in batch))

    pool.last_tick_at = now_dt.isoformat(timespec="seconds")
    if not had_error:
        pool.last_error = None
    pool.save_state(force=False)
    return {"recycled": recycled, "flights_pushed": pushed_now, "check_ins_sent": len(batch)}


async def rolling_worker(pool: RollingPoolManager) -> None:
    pool.ensure_pool(pool.pool_size)
    async with httpx.AsyncClient(timeout=20.0, trust_env=False) as client:
        while pool.running:
            try:
                await run_rolling_tick(pool, client)
            except asyncio.CancelledError:
                break
            except Exception as exc:
                pool.last_error = str(exc)
            await asyncio.sleep(max(0.05, pool.interval_sec))
    pool.save_state(force=True)
    pool.running = False
