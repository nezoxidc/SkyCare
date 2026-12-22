from __future__ import annotations

import asyncio
import heapq
import json
import math
import os
import random
import time
from collections import deque
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta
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

DEFAULT_POOL_SIZE = 42_500
DEFAULT_FLIGHTS_PER_DAY = 100
DEFAULT_HORIZON_DAYS = 90
DEFAULT_HORIZON_HOURS = DEFAULT_HORIZON_DAYS * 24  # 2160
DEFAULT_BOARDING_DAYS = 7
DEFAULT_CHECKIN_OPEN_HOURS = DEFAULT_BOARDING_DAYS * 24  # 168
DEFAULT_TARGET_LOAD_PCT = 92
DEFAULT_COOLDOWN_MINUTES = 120
DEFAULT_RATE_PER_SEC = 5.0

TODAY_PROBABILITY = 0.70
TOMORROW_PROBABILITY = 0.20
WEEK_PROBABILITY = 0.10

TODAY_CAP_PCT = 92
TOMORROW_CAP_PCT = 40
WEEK_CAP_PCT = 12

HORIZON_SCAN_INTERVAL_SEC = 60.0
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
    flight_date: date
    capacity: int
    taken_seats: set[str] = field(default_factory=set)
    assigned_pax: list[int] = field(default_factory=list)
    seq_counter: int = 0
    pushed_to_backend: bool = False

    def seat_available(self, target_pax: int) -> int:
        return max(0, target_pax - len(self.assigned_pax))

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
    Скользящий пул уникальных пассажиров (Option A, по умолчанию 42 500):
    - автоматически поддерживает расписание предстоящих рейсов на horizon_hours (90 дн = 2160 ч) по МСК;
    - регистрирует пассажиров только в 7-дневном окне (today / tomorrow / week), дни 8..90 остаются на 0%;
    - 3-уровневый приоритет и динамические лимиты заполнения:
      today (70%, строго от ближайшего к последнему, cap 92%),
      tomorrow (20%, ближайшие первыми, cap 40%),
      week (дни +2..+6, 10%, ближайшие первыми, cap 12%);
    - после вылета рейса (+ cooldown_minutes на случай задержки) возвращает пассажиров
      в конец FIFO-очереди free_pax и назначает их повторно с новыми event_id, PNR, местом и BCBP.
    """

    def __init__(self, gen_dir: Path, rng: random.Random | None = None) -> None:
        self.gen_dir = gen_dir
        self.rng = rng or random.Random()
        self.pool_size: int = DEFAULT_POOL_SIZE
        self.flights_per_day: int = DEFAULT_FLIGHTS_PER_DAY
        self.horizon_hours: int = DEFAULT_HORIZON_HOURS
        self.boarding_days: int = DEFAULT_BOARDING_DAYS
        self.checkin_open_hours: int = DEFAULT_CHECKIN_OPEN_HOURS
        self.target_load_pct: int = DEFAULT_TARGET_LOAD_PCT
        self.cooldown_minutes: int = DEFAULT_COOLDOWN_MINUTES
        self.rate_per_sec: float = DEFAULT_RATE_PER_SEC
        self.interval_sec, self.batch_size = compute_pacing(self.rate_per_sec)
        self.target_url: str = os.getenv("SKYCARE_BACKEND_URL", "http://127.0.0.1:8080").rstrip("/")
        self.api_key: str = os.getenv("SKYCARE_DCS_API_KEY", "skycare-dcs-demo-key")

        self.running: bool = False
        self.task: asyncio.Task | None = None
        self._wake_event: asyncio.Event | None = None

        self.passengers: list[dict[str, Any]] = []
        self.free_pax: deque[int] = deque()
        self.busy_pax: dict[int, datetime] = {}
        self._busy_heap: list[tuple[datetime, int]] = []
        self.active_flights: dict[tuple[str, str, str], ActiveFlight] = {}
        self.flights_by_date: dict[date, dict[tuple[str, str, str], ActiveFlight]] = {}
        self._unpushed_flights: dict[tuple[str, str, str], ActiveFlight] = {}
        self.used_pnrs_by_flight: dict[tuple[str, str, str], set[str]] = {}

        self._last_horizon_scan_mono: float | None = None
        self._last_horizon_ref_dt: datetime | None = None
        self._last_horizon_date: date | None = None
        self._last_horizon_cfg: tuple[int, int] | None = None

        self.sent_total: int = 0
        self.accepted: int = 0
        self.duplicates: int = 0
        self.errors: int = 0
        self.recycled_total: int = 0
        self.flights_pushed_total: int = 0
        self.today_picked_total: int = 0
        self.tomorrow_picked_total: int = 0
        self.week_picked_total: int = 0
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
        if self._wake_event is not None:
            self._wake_event.set()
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
                "bucket": event.get("bucket") or "today",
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
        self._busy_heap.clear()
        self.active_flights.clear()
        self.flights_by_date.clear()
        self._unpushed_flights.clear()
        self.used_pnrs_by_flight.clear()
        self._last_horizon_scan_mono = None
        self._last_horizon_ref_dt = None
        self._last_horizon_date = None
        self._last_horizon_cfg = None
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
            self._busy_heap = [(dt, idx) for idx, dt in busy.items()]
            heapq.heapify(self._busy_heap)
            busy_set = set(busy.keys())
            self.free_pax = deque(i for i in range(self.pool_size) if i not in busy_set)
            self.recycled_total = int(data.get("recycled_total", 0))
            self.flights_pushed_total = int(data.get("flights_pushed_total", 0))
            self.today_picked_total = int(data.get("today_picked_total", 0))
            self.tomorrow_picked_total = int(data.get("tomorrow_picked_total", 0))
            self.week_picked_total = int(data.get("week_picked_total", 0))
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
                "today_picked_total": self.today_picked_total,
                "tomorrow_picked_total": self.tomorrow_picked_total,
                "week_picked_total": self.week_picked_total,
                "busy_pax": {str(k): v.isoformat(timespec="seconds") for k, v in self.busy_pax.items()},
            }
            self._state_path().write_text(json.dumps(payload), encoding="utf-8")
            self._last_saved_ts = now_t
        except Exception:
            pass

    def tier_for_date(self, flight_date: date, today_msk: date) -> str | None:
        delta = (flight_date - today_msk).days
        if delta == 0:
            return "today"
        if delta == 1:
            return "tomorrow"
        if 2 <= delta < self.boarding_days:
            return "week"
        return None

    def cap_pct_for_tier(self, tier: str | None) -> int:
        if tier is None:
            return 0
        today_cap = max(10, min(100, self.target_load_pct))
        if tier == "today":
            return today_cap
        if tier == "tomorrow":
            return min(TOMORROW_CAP_PCT, today_cap)
        if tier == "week":
            return min(WEEK_CAP_PCT, today_cap)
        return 0

    def target_pax_for_tier(self, capacity: int, tier: str | None) -> int:
        pct = self.cap_pct_for_tier(tier)
        if pct <= 0:
            return 0
        return max(1, min(capacity, round(capacity * pct / 100.0)))

    def target_pax_for_flight(self, af: ActiveFlight, today_msk: date) -> int:
        return self.target_pax_for_tier(af.capacity, self.tier_for_date(af.flight_date, today_msk))

    def _should_scan_horizon(self, now_dt: datetime, now_mono: float, force: bool) -> bool:
        if force or self._last_horizon_scan_mono is None:
            return True
        if self._last_horizon_date != now_dt.date():
            return True
        if self._last_horizon_cfg != (self.horizon_hours, self.flights_per_day):
            return True
        if (now_mono - self._last_horizon_scan_mono) >= HORIZON_SCAN_INTERVAL_SEC:
            return True
        if (
            self._last_horizon_ref_dt is not None
            and abs((now_dt - self._last_horizon_ref_dt).total_seconds()) >= HORIZON_SCAN_INTERVAL_SEC
        ):
            return True
        return False

    def recycle_departed(self, now_dt: datetime) -> int:
        # 1. Возвращаем в конец FIFO-очереди пассажиров, чей рейс + cooldown уже прошли (O(released log N))
        released = 0
        while self._busy_heap and self._busy_heap[0][0] <= now_dt:
            rel_dt, idx = heapq.heappop(self._busy_heap)
            if self.busy_pax.get(idx) == rel_dt:
                del self.busy_pax[idx]
                self.free_pax.append(idx)
                released += 1
        if released:
            self.recycled_total += released

        # 2. Убираем уже вылетевшие рейсы, просматривая только прошедшие даты и текущий день МСК
        today_msk = now_dt.date()
        expired_dates = [d for d in self.flights_by_date if d < today_msk]
        for d in expired_dates:
            day_map = self.flights_by_date.pop(d)
            for k in day_map:
                self.active_flights.pop(k, None)
                self._unpushed_flights.pop(k, None)
                self.used_pnrs_by_flight.pop(k, None)

        today_map = self.flights_by_date.get(today_msk)
        if today_map:
            expired_today = [k for k, af in today_map.items() if af.sched_dt <= now_dt]
            for k in expired_today:
                del today_map[k]
                self.active_flights.pop(k, None)
                self._unpushed_flights.pop(k, None)
                self.used_pnrs_by_flight.pop(k, None)
            if not today_map:
                del self.flights_by_date[today_msk]
        return released

    def ensure_horizon_flights(self, now_dt: datetime, force: bool = False) -> list[dict[str, Any]]:
        now_mono = time.monotonic()
        if not self._should_scan_horizon(now_dt, now_mono, force):
            if not self._unpushed_flights:
                return []
            unpushed = [af for af in self._unpushed_flights.values() if af.sched_dt > now_dt]
            unpushed.sort(key=lambda af: (af.sched_dt, af.flight["flight_number"]))
            return [af.flight for af in unpushed]

        self._last_horizon_scan_mono = now_mono
        self._last_horizon_ref_dt = now_dt
        self._last_horizon_date = now_dt.date()
        self._last_horizon_cfg = (self.horizon_hours, self.flights_per_day)

        start_day = now_dt.date()
        end_dt = now_dt + timedelta(hours=self.horizon_hours)
        cutoff_start = now_dt + timedelta(minutes=5)
        days_needed = max(2, (end_dt.date() - start_day).days + 1)
        per_day = max(1, self.flights_per_day)
        routes_len = len(S7_ROUTES)
        aircraft_len = len(AIRCRAFT_POOL)

        day_slots = [
            (
                f"S7{1001 + idx}",
                (idx * 24) // per_day,
                (idx * 17) % 60,
                S7_ROUTES[idx % routes_len],
                AIRCRAFT_POOL[idx % aircraft_len],
            )
            for idx in range(per_day)
        ]

        to_push_pairs: list[tuple[datetime, str, dict[str, Any]]] = []
        active = self.active_flights
        by_date = self.flights_by_date
        unpushed_map = self._unpushed_flights

        for day_offset in range(days_needed):
            d = start_day + timedelta(days=day_offset)
            d_iso = d.isoformat()
            day_bucket = by_date.get(d)
            for fnum, hour, minute, (origin, dest), (aircraft, cap) in day_slots:
                sched = datetime(d.year, d.month, d.day, hour, minute, 0)
                if sched <= cutoff_start or sched > end_dt:
                    continue
                sched_iso = sched.isoformat(timespec="seconds")
                key = (fnum, d_iso, sched_iso)
                existing = active.get(key)
                if existing is None:
                    fl = {
                        "flight_number": fnum,
                        "carrier": "S7",
                        "flight_date": d_iso,
                        "origin": origin,
                        "destination": dest,
                        "scheduled_departure": sched_iso,
                        "actual_departure": None,
                        "aircraft_type": aircraft,
                        "capacity": cap,
                        "status": "scheduled",
                    }
                    af = ActiveFlight(
                        flight=fl,
                        sched_dt=sched,
                        flight_date=d,
                        capacity=cap,
                    )
                    active[key] = af
                    if day_bucket is None:
                        day_bucket = {}
                        by_date[d] = day_bucket
                    day_bucket[key] = af
                    unpushed_map[key] = af
                    to_push_pairs.append((sched, fnum, fl))
                elif not existing.pushed_to_backend:
                    unpushed_map[key] = existing
                    to_push_pairs.append((sched, fnum, existing.flight))

        to_push_pairs.sort(key=lambda item: (item[0], item[1]))
        return [item[2] for item in to_push_pairs]

    def mark_flights_pushed(self, flights: list[dict[str, Any]]) -> None:
        for fl in flights:
            key = _flight_key(fl)
            af = self.active_flights.get(key)
            if af is not None:
                af.pushed_to_backend = True
            self._unpushed_flights.pop(key, None)
        self.flights_pushed_total += len(flights)

    def build_next_batch(self, count: int, now_dt: datetime | None = None) -> list[dict[str, Any]]:
        if not self.passengers:
            self.ensure_pool(self.pool_size)
        ref = now_dt or now_msk_naive()
        self.recycle_departed(ref)
        self.ensure_horizon_flights(ref)

        if not self.free_pax:
            return []

        today_msk = ref.date()
        cutoff_start = ref + timedelta(minutes=5)

        # Просматриваем только 7-дневное окно посадки (дни 0..6, ~700 рейсов), не сканируя дни 8..90
        tier_buckets: dict[str, list[tuple[ActiveFlight, int]]] = {
            "today": [],
            "tomorrow": [],
            "week": [],
        }
        for offset in range(max(1, self.boarding_days)):
            d = today_msk + timedelta(days=offset)
            day_map = self.flights_by_date.get(d)
            if not day_map:
                continue
            tier = self.tier_for_date(d, today_msk)
            if tier is None:
                continue
            bucket = tier_buckets[tier]
            for af in day_map.values():
                if not af.pushed_to_backend or af.sched_dt <= cutoff_start:
                    continue
                target_pax = self.target_pax_for_tier(af.capacity, tier)
                if af.seat_available(target_pax) > 0:
                    bucket.append((af, target_pax))

        # Строго от ближайшего к последнему (sched_dt ASC, flight_number ASC) в каждом тире
        for bucket in tier_buckets.values():
            bucket.sort(key=lambda pair: (pair[0].sched_dt, pair[0].flight["flight_number"]))

        if not any(tier_buckets.values()):
            return []

        tier_order = (
            ("today", TODAY_PROBABILITY),
            ("tomorrow", TOMORROW_PROBABILITY),
            ("week", WEEK_PROBABILITY),
        )
        indices = {"today": 0, "tomorrow": 0, "week": 0}
        batch: list[dict[str, Any]] = []

        for _ in range(max(1, count)):
            if not self.free_pax:
                break

            available: list[tuple[str, float, ActiveFlight]] = []
            for tname, weight in tier_order:
                bucket = tier_buckets[tname]
                idx = indices[tname]
                while idx < len(bucket) and bucket[idx][0].seat_available(bucket[idx][1]) <= 0:
                    idx += 1
                indices[tname] = idx
                if idx < len(bucket):
                    available.append((tname, weight, bucket[idx][0]))

            if not available:
                break

            if len(available) == 1:
                bucket_name, _, chosen = available[0]
            else:
                total_w = sum(item[1] for item in available)
                r = self.rng.random() * total_w
                acc = 0.0
                bucket_name, _, chosen = available[-1]
                for tname, weight, af in available:
                    acc += weight
                    if r < acc:
                        bucket_name = tname
                        chosen = af
                        break

            if bucket_name == "today":
                self.today_picked_total += 1
            elif bucket_name == "tomorrow":
                self.tomorrow_picked_total += 1
            else:
                self.week_picked_total += 1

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
            heapq.heappush(self._busy_heap, (release_at, pax_idx))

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
        today_msk = ref.date()

        total_seats = 0
        filled_seats = 0
        boarding_window_flights = 0
        for offset in range(max(1, self.boarding_days)):
            d = today_msk + timedelta(days=offset)
            day_map = self.flights_by_date.get(d)
            if not day_map:
                continue
            tier = self.tier_for_date(d, today_msk)
            for af in day_map.values():
                if af.sched_dt <= ref:
                    continue
                target = self.target_pax_for_tier(af.capacity, tier)
                if target > 0:
                    boarding_window_flights += 1
                    total_seats += target
                    filled_seats += len(af.assigned_pax)
        avg_load = round((filled_seats / total_seats) * 100, 1) if total_seats > 0 else 0.0

        top_flights: list[dict[str, Any]] = []
        for d in sorted(self.flights_by_date):
            if d < today_msk:
                continue
            day_upcoming = [af for af in self.flights_by_date[d].values() if af.sched_dt > ref]
            if not day_upcoming:
                continue
            day_upcoming.sort(key=lambda af: (af.sched_dt, af.flight["flight_number"]))
            tier = self.tier_for_date(d, today_msk)
            bucket_label = tier or "week"
            for af in day_upcoming:
                fl = af.flight
                sched_raw = str(fl.get("scheduled_departure") or "")
                filled = len(af.assigned_pax)
                target = self.target_pax_for_tier(af.capacity, tier)
                top_flights.append(
                    {
                        "flight_number": fl.get("flight_number"),
                        "origin": fl.get("origin"),
                        "destination": fl.get("destination"),
                        "flight_date": fl.get("flight_date"),
                        "scheduled_time": sched_raw[11:16] if len(sched_raw) >= 16 else "",
                        "bucket": bucket_label,
                        "filled": filled,
                        "target": target,
                        "capacity": af.capacity,
                        "pct": round((filled / target) * 100, 1) if target > 0 else 0.0,
                    }
                )
                if len(top_flights) >= TOP_FLIGHTS_LIMIT:
                    break
            if len(top_flights) >= TOP_FLIGHTS_LIMIT:
                break

        today_prob_pct = int(round(TODAY_PROBABILITY * 100))
        tomorrow_prob_pct = int(round(TOMORROW_PROBABILITY * 100))
        week_prob_pct = int(round(WEEK_PROBABILITY * 100))
        return {
            "running": self.running,
            "pool_size": self.pool_size,
            "busy_passengers": len(self.busy_pax),
            "free_passengers": len(self.free_pax),
            "recycled_total": self.recycled_total,
            "flights_per_day": self.flights_per_day,
            "horizon_days": self.horizon_hours // 24,
            "horizon_hours": self.horizon_hours,
            "boarding_days": self.boarding_days,
            "boarding_window_flights": boarding_window_flights,
            "checkin_open_hours": self.checkin_open_hours,
            "target_load_pct": self.target_load_pct,
            "cooldown_minutes": self.cooldown_minutes,
            "rate_per_sec": self.rate_per_sec,
            "actual_rate_per_sec": self.actual_rate_per_sec(),
            "today_prob_pct": today_prob_pct,
            "tomorrow_prob_pct": tomorrow_prob_pct,
            "week_prob_pct": week_prob_pct,
            "today_cap_pct": self.cap_pct_for_tier("today"),
            "tomorrow_cap_pct": self.cap_pct_for_tier("tomorrow"),
            "week_cap_pct": self.cap_pct_for_tier("week"),
            "today_picked_total": self.today_picked_total,
            "tomorrow_picked_total": self.tomorrow_picked_total,
            "week_picked_total": self.week_picked_total,
            "nearest_prob_pct": today_prob_pct,
            "future_prob_pct": tomorrow_prob_pct + week_prob_pct,
            "nearest_picked_total": self.today_picked_total,
            "future_picked_total": self.tomorrow_picked_total + self.week_picked_total,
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

    # 1. Дозагружаем новые рейсы на дальнем крае 90-дневного расписания (кэш 60с)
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

    # 2. Заполняем 7-дневное окно (70% today / 20% tomorrow / 10% week) из свободного пула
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


async def run_rolling_burst(
    pool: RollingPoolManager,
    client: httpx.AsyncClient,
    count: int,
    concurrency: int = 20,
) -> dict[str, Any]:
    """Мгновенно добавляет заданное количество уникальных пассажиров вне фонового потока."""
    started = time.perf_counter()
    now_dt = now_msk_naive()
    pool.ensure_pool(pool.pool_size)
    recycled = pool.recycle_departed(now_dt)

    # 1. Гарантируем, что рейсы 90-дневного горизонта загружены в SkyCare Backend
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
                return {
                    "status": "error",
                    "recycled": recycled,
                    "flights_pushed": pushed_now,
                    "sent": 0,
                    "accepted": 0,
                    "duplicates": 0,
                    "errors": 1,
                    "elapsed_sec": round(time.perf_counter() - started, 2),
                    "error": pool.last_error,
                }
            pool.mark_flights_pushed(chunk)
            pushed_now += len(chunk)

    # 2. Генерируем пачку регистраций (70% today / 20% tomorrow / 10% week) и отправляем параллельно
    batch = pool.build_next_batch(max(1, int(count)), now_dt)
    accepted_now = 0
    dups_now = 0
    errors_now = 0
    had_error = False

    if batch:
        headers = {"X-Api-Key": pool.api_key, "Content-Type": "application/json"}
        sem = asyncio.Semaphore(max(1, min(50, int(concurrency))))

        async def _send_one(payload: dict[str, Any]) -> None:
            nonlocal accepted_now, dups_now, errors_now, had_error
            wire_payload = {k: v for k, v in payload.items() if k != "bucket"}
            async with sem:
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
                        accepted_now += 1
                    elif r.status_code == 409:
                        pool.duplicates += 1
                        dups_now += 1
                    else:
                        pool.errors += 1
                        errors_now += 1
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
                    errors_now += 1
                    pool._record_send_event(payload, 0, sent_at)
                    pool.last_error = str(exc)

        await asyncio.gather(*(_send_one(item) for item in batch))

    pool.last_tick_at = now_dt.isoformat(timespec="seconds")
    if not had_error:
        pool.last_error = None
    pool.save_state(force=True)
    return {
        "status": "ok",
        "recycled": recycled,
        "flights_pushed": pushed_now,
        "sent": len(batch),
        "accepted": accepted_now,
        "duplicates": dups_now,
        "errors": errors_now,
        "elapsed_sec": round(time.perf_counter() - started, 2),
    }


async def rolling_worker(pool: RollingPoolManager) -> None:
    pool.ensure_pool(pool.pool_size)
    wake = asyncio.Event()
    pool._wake_event = wake
    try:
        async with httpx.AsyncClient(timeout=30.0, trust_env=False) as client:
            while pool.running:
                t0 = time.monotonic()
                try:
                    await run_rolling_tick(pool, client)
                except asyncio.CancelledError:
                    break
                except Exception as exc:
                    pool.last_error = str(exc)
                elapsed = time.monotonic() - t0
                remaining = max(0.02, pool.interval_sec - elapsed)
                wake.clear()
                try:
                    await asyncio.wait_for(wake.wait(), timeout=remaining)
                except asyncio.TimeoutError:
                    pass
    finally:
        pool._wake_event = None
        pool.save_state(force=True)
        pool.running = False
