from datetime import datetime, timedelta
import random
import time

from fastapi.testclient import TestClient

from app.main import app
from app.rolling_pool import (
    DEFAULT_BOARDING_DAYS,
    DEFAULT_CHECKIN_OPEN_HOURS,
    DEFAULT_COOLDOWN_MINUTES,
    DEFAULT_FLIGHTS_PER_DAY,
    DEFAULT_HORIZON_DAYS,
    DEFAULT_HORIZON_HOURS,
    DEFAULT_POOL_SIZE,
    DEFAULT_TARGET_LOAD_PCT,
    TODAY_CAP_PCT,
    TODAY_PROBABILITY,
    TOMORROW_CAP_PCT,
    TOMORROW_PROBABILITY,
    WEEK_CAP_PCT,
    WEEK_PROBABILITY,
    RollingPoolManager,
    compute_pacing,
    run_rolling_tick,
)
from app.routers import dcs as dcs_router

client = TestClient(app)


def test_rolling_pool_defaults_90d_horizon_and_equilibrium_headroom(tmp_path) -> None:
    assert DEFAULT_POOL_SIZE == 42_500
    assert DEFAULT_FLIGHTS_PER_DAY == 100
    assert DEFAULT_HORIZON_DAYS == 90
    assert DEFAULT_HORIZON_HOURS == 2160
    assert DEFAULT_BOARDING_DAYS == 7
    assert DEFAULT_CHECKIN_OPEN_HOURS == 168
    assert DEFAULT_TARGET_LOAD_PCT == 92
    assert DEFAULT_COOLDOWN_MINUTES == 120
    assert TODAY_PROBABILITY == 0.70
    assert TOMORROW_PROBABILITY == 0.20
    assert WEEK_PROBABILITY == 0.10
    assert TODAY_CAP_PCT == 92
    assert TOMORROW_CAP_PCT == 40
    assert WEEK_CAP_PCT == 12

    # RollingStartRequest defaults & 90-day horizon bound
    req = dcs_router.RollingStartRequest()
    assert req.pool_size == 42_500
    assert req.horizon_hours == 2160
    assert req.checkin_open_hours == 168
    assert dcs_router.RollingStartRequest(horizon_hours=2160).horizon_hours == 2160

    # Verify full 90-day schedule generation (~9,000 flights) & zero boarding beyond 7 days
    pool = RollingPoolManager(tmp_path, rng=random.Random(101))
    pool.ensure_pool(pool_size=2000)

    t0 = datetime(2026, 12, 21, 10, 0, 0)
    flights = pool.ensure_horizon_flights(t0)
    assert 8_950 <= len(flights) <= 9_050
    assert len(pool.active_flights) == len(flights)
    pool.mark_flights_pushed(flights)

    # Cached horizon scan: repeated call within 60s on same date must return [] without rescanning
    assert pool.ensure_horizon_flights(t0 + timedelta(seconds=10)) == []

    # Check exact seat equilibrium across 7-day boarding window at full 100 flights/day
    full_day_today = sum(
        pool.target_pax_for_tier(af.capacity, "today")
        for af in pool.flights_by_date[t0.date() + timedelta(days=1)].values()
    )
    full_day_tomorrow = sum(
        pool.target_pax_for_tier(af.capacity, "tomorrow")
        for af in pool.flights_by_date[t0.date() + timedelta(days=1)].values()
    )
    full_5days_week = 5 * sum(
        pool.target_pax_for_tier(af.capacity, "week")
        for af in pool.flights_by_date[t0.date() + timedelta(days=1)].values()
    )
    cooldown_seats = round(full_day_today * (DEFAULT_COOLDOWN_MINUTES / 1440.0))
    equilibrium = full_day_today + full_day_tomorrow + full_5days_week + cooldown_seats
    assert 38_100 <= equilibrium <= 38_400
    headroom_pct = ((DEFAULT_POOL_SIZE - equilibrium) / equilibrium) * 100.0
    assert headroom_pct >= 10.0, f"Pool headroom below 10%: {headroom_pct:.2f}%"

    # Days 8..90 (offset >= 7) must have target_pax == 0 and NEVER receive any passengers
    for offset in range(DEFAULT_BOARDING_DAYS, 90):
        d = t0.date() + timedelta(days=offset)
        for af in pool.flights_by_date.get(d, {}).values():
            assert pool.tier_for_date(af.flight_date, t0.date()) is None
            assert pool.target_pax_for_flight(af, t0.date()) == 0

    batch = pool.build_next_batch(1500, now_dt=t0)
    assert len(batch) == 1500
    max_allowed_date = t0.date() + timedelta(days=DEFAULT_BOARDING_DAYS - 1)
    for item in batch:
        fdate = datetime.fromisoformat(item["scheduled_departure"]).date()
        assert t0.date() <= fdate <= max_allowed_date
        assert item["bucket"] in ("today", "tomorrow", "week")

    for offset in range(DEFAULT_BOARDING_DAYS, 90):
        d = t0.date() + timedelta(days=offset)
        for af in pool.flights_by_date.get(d, {}).values():
            assert len(af.assigned_pax) == 0

    # Performance sanity: build_next_batch + snapshot must stay fast even with ~9,000 active flights
    t_perf = time.perf_counter()
    for _ in range(10):
        pool.build_next_batch(10, now_dt=t0 + timedelta(seconds=1))
        pool.snapshot(now_dt=t0 + timedelta(seconds=1))
    elapsed_ms = (time.perf_counter() - t_perf) * 1000.0
    assert elapsed_ms < 500.0, f"10 ticks + snapshots took too long with 9,000 flights: {elapsed_ms:.1f}ms"


def test_rolling_pool_three_tier_weights_strict_today_order_and_spillover(tmp_path) -> None:
    pool = RollingPoolManager(tmp_path, rng=random.Random(42))
    pool.flights_per_day = 24
    pool.horizon_hours = 14 * 24
    pool.ensure_pool(pool_size=3000)

    t0 = datetime(2026, 12, 21, 8, 0, 0)
    flights = pool.ensure_horizon_flights(t0)
    pool.mark_flights_pushed(flights)

    batch = pool.build_next_batch(1000, now_dt=t0)
    assert len(batch) == 1000
    today_items = [item for item in batch if item["bucket"] == "today"]
    tomorrow_items = [item for item in batch if item["bucket"] == "tomorrow"]
    week_items = [item for item in batch if item["bucket"] == "week"]

    assert len(today_items) == pool.today_picked_total
    assert len(tomorrow_items) == pool.tomorrow_picked_total
    assert len(week_items) == pool.week_picked_total
    assert len(today_items) + len(tomorrow_items) + len(week_items) == 1000

    # Verify 70% / 20% / 10% distribution within statistical bounds
    today_ratio = len(today_items) / 1000.0
    tomorrow_ratio = len(tomorrow_items) / 1000.0
    week_ratio = len(week_items) / 1000.0
    assert 0.64 <= today_ratio <= 0.76, f"Unexpected today ratio: {today_ratio}"
    assert 0.15 <= tomorrow_ratio <= 0.25, f"Unexpected tomorrow ratio: {tomorrow_ratio}"
    assert 0.06 <= week_ratio <= 0.15, f"Unexpected week ratio: {week_ratio}"

    # Verify strictly nearest-to-last ordering within `today`:
    # scheduled_departure must be monotonically non-decreasing, and earliest flight fills to 92% cap first
    today_scheds = [
        (datetime.fromisoformat(item["scheduled_departure"]), item["flight_number"])
        for item in today_items
    ]
    assert today_scheds == sorted(today_scheds)

    earliest_today_flights = sorted(
        (af for af in pool.flights_by_date[t0.date()].values() if af.sched_dt > t0 + timedelta(minutes=5)),
        key=lambda af: (af.sched_dt, af.flight["flight_number"]),
    )
    first_today = earliest_today_flights[0]
    first_target = pool.target_pax_for_tier(first_today.capacity, "today")
    assert len(first_today.assigned_pax) == first_target
    assert first_target == round(first_today.capacity * TODAY_CAP_PCT / 100.0)

    # Verify spillover when `today` is completely full -> spills into `tomorrow` and `week` (tomorrow > week)
    for af in pool.flights_by_date[t0.date()].values():
        t_cap = pool.target_pax_for_tier(af.capacity, "today")
        af.assigned_pax = list(range(t_cap))

    spill_batch = pool.build_next_batch(300, now_dt=t0)
    assert len(spill_batch) == 300
    assert all(item["bucket"] in ("tomorrow", "week") for item in spill_batch)
    spill_tomorrow = sum(1 for item in spill_batch if item["bucket"] == "tomorrow")
    spill_week = sum(1 for item in spill_batch if item["bucket"] == "week")
    assert spill_tomorrow > spill_week > 0

    # Verify spillover when BOTH `today` and `tomorrow` are full -> 100% spills into `week`
    for af in pool.flights_by_date[t0.date() + timedelta(days=1)].values():
        t_cap = pool.target_pax_for_tier(af.capacity, "tomorrow")
        af.assigned_pax = list(range(t_cap))

    week_only = pool.build_next_batch(100, now_dt=t0)
    assert len(week_only) == 100
    assert all(item["bucket"] == "week" for item in week_only)

    # When days 0..6 are all at cap, days 8..90 must STILL stay at 0% (batch returns [])
    for offset in range(2, DEFAULT_BOARDING_DAYS):
        for af in pool.flights_by_date[t0.date() + timedelta(days=offset)].values():
            w_cap = pool.target_pax_for_tier(af.capacity, "week")
            af.assigned_pax = list(range(w_cap))
    assert pool.build_next_batch(50, now_dt=t0) == []


def test_dynamic_per_tier_caps_increase_as_flight_approaches(tmp_path) -> None:
    pool = RollingPoolManager(tmp_path, rng=random.Random(17))
    pool.flights_per_day = 10
    pool.horizon_hours = 15 * 24
    pool.ensure_pool(pool_size=2000)

    # Pick a flight scheduled on 2026-12-26
    target_date = datetime(2026, 12, 26, 18, 0, 0).date()

    # Day -9 (2026-12-17): outside 7-day boarding window -> 0% cap
    t_far = datetime(2026, 12, 17, 10, 0, 0)
    flights = pool.ensure_horizon_flights(t_far)
    pool.mark_flights_pushed(flights)
    # Pick an evening flight on 2026-12-26 so it is still upcoming on 2026-12-26 00:01
    target_af = sorted(
        pool.flights_by_date[target_date].values(),
        key=lambda af: (af.sched_dt, af.flight["flight_number"]),
    )[-1]
    cap = target_af.capacity
    assert pool.tier_for_date(target_af.flight_date, t_far.date()) is None
    assert pool.target_pax_for_flight(target_af, t_far.date()) == 0

    # Day -4 (2026-12-22): enters `week` tier -> 12% cap
    t_week = datetime(2026, 12, 22, 10, 0, 0)
    week_cap = round(cap * WEEK_CAP_PCT / 100.0)
    assert pool.tier_for_date(target_af.flight_date, t_week.date()) == "week"
    assert pool.target_pax_for_flight(target_af, t_week.date()) == week_cap

    # Fill all earlier boarding flights so only target_af has open seats in `week`
    for d, day_map in pool.flights_by_date.items():
        tier = pool.tier_for_date(d, t_week.date())
        if tier is None:
            continue
        for af in day_map.values():
            if af is not target_af:
                af.assigned_pax = list(range(pool.target_pax_for_tier(af.capacity, tier)))

    b_week = pool.build_next_batch(500, now_dt=t_week)
    assert len(b_week) == week_cap
    assert len(target_af.assigned_pax) == week_cap
    assert all(ev["bucket"] == "week" for ev in b_week)

    # Day -1 (2026-12-25): slides into `tomorrow` tier -> cap rises automatically to 40%
    t_tomorrow = datetime(2026, 12, 25, 10, 0, 0)
    tomorrow_cap = round(cap * TOMORROW_CAP_PCT / 100.0)
    assert tomorrow_cap > week_cap
    assert pool.tier_for_date(target_af.flight_date, t_tomorrow.date()) == "tomorrow"
    assert pool.target_pax_for_flight(target_af, t_tomorrow.date()) == tomorrow_cap

    for d, day_map in pool.flights_by_date.items():
        tier = pool.tier_for_date(d, t_tomorrow.date())
        if tier is None:
            continue
        for af in day_map.values():
            if af is not target_af:
                af.assigned_pax = list(range(pool.target_pax_for_tier(af.capacity, tier)))

    b_tomorrow = pool.build_next_batch(500, now_dt=t_tomorrow)
    assert len(b_tomorrow) == tomorrow_cap - week_cap
    assert len(target_af.assigned_pax) == tomorrow_cap
    assert all(ev["bucket"] == "tomorrow" for ev in b_tomorrow)

    # Day 0 (2026-12-26 early morning): slides into `today` tier -> cap rises automatically to 92%
    t_today = datetime(2026, 12, 26, 0, 1, 0)
    today_cap = round(cap * TODAY_CAP_PCT / 100.0)
    assert today_cap > tomorrow_cap
    assert pool.tier_for_date(target_af.flight_date, t_today.date()) == "today"
    assert pool.target_pax_for_flight(target_af, t_today.date()) == today_cap

    for d, day_map in pool.flights_by_date.items():
        tier = pool.tier_for_date(d, t_today.date())
        if tier is None:
            continue
        for af in day_map.values():
            if af is not target_af:
                af.assigned_pax = list(range(pool.target_pax_for_tier(af.capacity, tier)))

    b_today = pool.build_next_batch(500, now_dt=t_today)
    assert len(b_today) == today_cap - tomorrow_cap
    assert len(target_af.assigned_pax) == today_cap
    assert all(ev["bucket"] == "today" for ev in b_today)


def test_rolling_pool_fifo_recycling_and_fresh_credentials(tmp_path) -> None:
    pool = RollingPoolManager(tmp_path, rng=random.Random(7))
    pool.flights_per_day = 24
    pool.horizon_hours = 48
    pool.target_load_pct = 50
    pool.cooldown_minutes = 120
    pool.ensure_pool(pool_size=100)

    assert pool.pool_size == 100
    assert len(pool.free_pax) == 100

    t0 = datetime(2026, 12, 21, 15, 0, 0)
    first_flights = pool.ensure_horizon_flights(t0)
    assert len(first_flights) >= 40
    pool.mark_flights_pushed(first_flights)

    # Repeating ensure_horizon_flights at the same time must NOT re-push already pushed flights
    assert pool.ensure_horizon_flights(t0) == []

    # Drain all 100 passengers across upcoming flights — strict Option A: zero duplicate passengers!
    batch1 = pool.build_next_batch(150, now_dt=t0)
    assert len(batch1) == 100
    assert len(pool.free_pax) == 0
    assert len(pool.busy_pax) == 100
    seen_ids = {item["passenger"]["external_id"] for item in batch1}
    assert len(seen_ids) == 100
    first_events = {item["event_id"] for item in batch1}
    first_pnrs = {(item["flight_number"], item["pnr"]) for item in batch1}

    # No free passengers left at t0
    assert pool.build_next_batch(10, now_dt=t0) == []

    # Right after earliest flight departs (+30m), cooldown (120m) STILL keeps passengers reserved!
    earliest_sched = min(datetime.fromisoformat(fl["scheduled_departure"]) for fl in first_flights)
    assert pool.recycle_departed(earliest_sched + timedelta(minutes=30)) == 0
    assert len(pool.free_pax) == 0

    # After departure + cooldown (120m), passengers from departed flight are recycled into FIFO queue!
    t_after = earliest_sched + timedelta(minutes=125)
    released = pool.recycle_departed(t_after)
    assert released > 0
    assert len(pool.free_pax) == released

    # Horizon slides forward and yields new flights to fill
    new_flights = pool.ensure_horizon_flights(t_after)
    pool.mark_flights_pushed(new_flights)

    batch2 = pool.build_next_batch(released, now_dt=t_after)
    assert len(batch2) == released
    for item in batch2:
        assert item["event_id"] not in first_events
        assert (item["flight_number"], item["pnr"]) not in first_pnrs
        assert item["barcode"].startswith("M1")
        assert datetime.fromisoformat(item["scheduled_departure"]) > t_after


def test_rolling_endpoints_status_and_stop(tmp_path, monkeypatch) -> None:
    tmp_pool = RollingPoolManager(tmp_path, rng=random.Random(3))
    tmp_pool.ensure_pool(pool_size=20)
    monkeypatch.setattr(dcs_router, "rolling_pool", tmp_pool)

    st = client.get("/api/dcs/rolling/status")
    assert st.status_code == 200
    body = st.json()
    assert body["running"] is False
    assert body["pool_size"] == 20
    assert body["free_passengers"] == 20
    assert body["horizon_days"] == 90
    assert body["boarding_days"] == 7
    assert body["today_prob_pct"] == 70
    assert body["tomorrow_prob_pct"] == 20
    assert body["week_prob_pct"] == 10
    assert body["today_cap_pct"] == 92
    assert body["tomorrow_cap_pct"] == 40
    assert body["week_cap_pct"] == 12

    stop = client.post("/api/dcs/rolling/stop")
    assert stop.status_code == 200
    assert stop.json()["status"] == "stopped"


def test_rolling_burst_endpoint_adds_passengers_while_stopped(tmp_path, monkeypatch) -> None:
    import httpx

    tmp_pool = RollingPoolManager(tmp_path, rng=random.Random(11))
    tmp_pool.flights_per_day = 24
    tmp_pool.horizon_hours = 14 * 24
    tmp_pool.ensure_pool(pool_size=200)
    monkeypatch.setattr(dcs_router, "rolling_pool", tmp_pool)

    imported_flights: list[int] = []
    sent_checkins: list[dict] = []

    class FakeResp:
        def __init__(self, status_code: int, payload: dict) -> None:
            self.status_code = status_code
            self._payload = payload
            self.text = str(payload)

        def json(self):
            return self._payload

    async def fake_post(self, url, json=None, headers=None, **kwargs):
        if url.endswith("/api/v1/flights/import"):
            imported_flights.append(len(json["flights"]))
            return FakeResp(200, {"imported_count": len(json["flights"])})
        if url.endswith("/api/v1/integrations/dcs/check-ins"):
            sent_checkins.append(json)
            return FakeResp(200, {"status": "accepted"})
        return FakeResp(404, {})

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)

    # Burst must work cleanly even when rolling stream is stopped
    assert tmp_pool.running is False
    res = client.post("/api/dcs/rolling/burst", json={"count": 35, "target_url": "http://backend:8080"})
    assert res.status_code == 200
    body = res.json()
    assert body["status"] == "ok"
    assert body["flights_pushed"] > 0
    assert body["sent"] == 35
    assert body["accepted"] == 35
    assert body["errors"] == 0
    assert len(sent_checkins) == 35
    assert all("bucket" not in p for p in sent_checkins)
    assert len(imported_flights) >= 1
    assert body["state"]["running"] is False
    assert body["state"]["sent_total"] == 35
    assert len(body["state"]["recent_events"]) == 25
    assert len(body["state"]["top_flights"]) > 0


def test_compute_pacing_accuracy() -> None:
    for rate in (0.1, 0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 50.0):
        interval_sec, batch_size = compute_pacing(rate)
        assert interval_sec >= 0.05
        assert 1 <= batch_size <= 20
        effective_rate = batch_size / interval_sec
        assert abs(effective_rate - rate) / rate < 0.02, (
            f"rate={rate} -> interval={interval_sec}, batch={batch_size}, eff={effective_rate}"
        )


def test_rolling_rate_endpoint_and_snapshot_telemetry(tmp_path, monkeypatch) -> None:
    import asyncio
    import httpx

    tmp_pool = RollingPoolManager(tmp_path, rng=random.Random(11))
    tmp_pool.flights_per_day = 24
    tmp_pool.horizon_hours = 14 * 24
    tmp_pool.ensure_pool(pool_size=200)
    monkeypatch.setattr(dcs_router, "rolling_pool", tmp_pool)

    # Live rate update
    rate_res = client.post("/api/dcs/rolling/rate", json={"rate_per_sec": 12.5})
    assert rate_res.status_code == 200
    rate_body = rate_res.json()
    assert rate_body["status"] == "updated"
    assert rate_body["rate_per_sec"] == 12.5
    assert tmp_pool.rate_per_sec == 12.5
    expected_interval, expected_batch = compute_pacing(12.5)
    assert tmp_pool.interval_sec == expected_interval
    assert tmp_pool.batch_size == expected_batch

    # Out-of-range rate rejected
    bad = client.post("/api/dcs/rolling/rate", json={"rate_per_sec": 100.0})
    assert bad.status_code == 422

    # Run a single tick with mocked HTTP to populate recent_events, top_flights, and actual_rate_per_sec
    sent_payloads: list[dict] = []

    class FakeResp:
        status_code = 200
        text = '{"ok": true}'

        def json(self):
            return {"ok": True}

    async def fake_post(self, url, json=None, headers=None, **kwargs):
        if "check-ins" in url:
            sent_payloads.append(json)
        return FakeResp()

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)

    async def _run():
        async with httpx.AsyncClient() as hc:
            return await run_rolling_tick(tmp_pool, hc)

    tick_res = asyncio.run(_run())
    assert tick_res["check_ins_sent"] == expected_batch
    assert len(sent_payloads) == expected_batch
    assert all("bucket" not in p for p in sent_payloads)

    st = client.get("/api/dcs/rolling/status")
    assert st.status_code == 200
    snap = st.json()
    assert snap["rate_per_sec"] == 12.5
    assert snap["actual_rate_per_sec"] > 0
    assert snap["today_prob_pct"] == 70
    assert snap["tomorrow_prob_pct"] == 20
    assert snap["week_prob_pct"] == 10
    assert (
        snap["today_picked_total"] + snap["tomorrow_picked_total"] + snap["week_picked_total"]
        == expected_batch
    )

    assert len(snap["recent_events"]) == expected_batch
    ev = snap["recent_events"][0]
    for key in (
        "event_id",
        "flight_number",
        "origin",
        "destination",
        "flight_date",
        "scheduled_time",
        "bucket",
        "passenger_name",
        "pnr",
        "seat",
        "http_status",
        "sent_at",
    ):
        assert key in ev
    assert ev["bucket"] in ("today", "tomorrow", "week")
    assert ev["http_status"] == 200

    assert 1 <= len(snap["top_flights"]) <= 10
    tf = snap["top_flights"][0]
    for key in (
        "flight_number",
        "origin",
        "destination",
        "flight_date",
        "scheduled_time",
        "bucket",
        "filled",
        "target",
        "capacity",
        "pct",
    ):
        assert key in tf
    assert tf["bucket"] in ("today", "tomorrow", "week")
