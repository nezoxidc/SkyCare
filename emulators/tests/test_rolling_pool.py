from datetime import datetime, timedelta
import random

from fastapi.testclient import TestClient

from app.main import app
from app.rolling_pool import (
    DEFAULT_CHECKIN_OPEN_HOURS,
    DEFAULT_COOLDOWN_MINUTES,
    DEFAULT_HORIZON_HOURS,
    DEFAULT_POOL_SIZE,
    DEFAULT_TARGET_LOAD_PCT,
    NEAREST_BUCKET_HOURS,
    NEAREST_PROBABILITY,
    RollingPoolManager,
    compute_pacing,
    run_rolling_tick,
)
from app.routers import dcs as dcs_router

client = TestClient(app)


def test_rolling_pool_fifo_recycling_and_fresh_credentials(tmp_path) -> None:
    pool = RollingPoolManager(tmp_path, rng=random.Random(7))
    pool.flights_per_day = 24
    pool.horizon_hours = 48
    pool.checkin_open_hours = 24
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

    # Drain all 100 passengers across nearest upcoming flights — zero duplicates allowed!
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

    stop = client.post("/api/dcs/rolling/stop")
    assert stop.status_code == 200
    assert stop.json()["status"] == "stopped"


def test_rolling_pool_defaults_and_70_30_distribution(tmp_path) -> None:
    assert DEFAULT_POOL_SIZE == 30_000
    assert DEFAULT_TARGET_LOAD_PCT == 92
    assert DEFAULT_COOLDOWN_MINUTES == 120
    assert DEFAULT_HORIZON_HOURS == 48
    assert DEFAULT_CHECKIN_OPEN_HOURS == 48
    assert NEAREST_BUCKET_HOURS == 12
    assert NEAREST_PROBABILITY == 0.70

    pool = RollingPoolManager(tmp_path, rng=random.Random(42))
    pool.flights_per_day = 24
    pool.horizon_hours = 48
    pool.checkin_open_hours = 48
    pool.target_load_pct = 92
    pool.ensure_pool(pool_size=2500)

    t0 = datetime(2026, 12, 21, 15, 0, 0)
    flights = pool.ensure_horizon_flights(t0)
    pool.mark_flights_pushed(flights)

    batch = pool.build_next_batch(1000, now_dt=t0)
    assert len(batch) == 1000
    nearest_count = sum(1 for item in batch if item["bucket"] == "nearest")
    future_count = sum(1 for item in batch if item["bucket"] == "future")
    assert nearest_count == pool.nearest_picked_total
    assert future_count == pool.future_picked_total
    assert nearest_count + future_count == 1000
    nearest_ratio = nearest_count / 1000.0
    assert 0.60 <= nearest_ratio <= 0.80, f"Unexpected nearest ratio: {nearest_ratio}"

    # Verify fallback when nearest bucket is completely filled
    nearest_end = t0 + timedelta(hours=NEAREST_BUCKET_HOURS)
    for af in pool.active_flights.values():
        if af.sched_dt <= nearest_end:
            af.assigned_pax = list(range(af.target_pax))
    fallback_batch = pool.build_next_batch(50, now_dt=t0)
    assert len(fallback_batch) == 50
    assert all(item["bucket"] == "future" for item in fallback_batch)

    # Verify fallback when future bucket is completely filled
    pool2 = RollingPoolManager(tmp_path / "p2", rng=random.Random(99))
    pool2.flights_per_day = 24
    pool2.horizon_hours = 48
    pool2.checkin_open_hours = 48
    pool2.ensure_pool(pool_size=200)
    f2 = pool2.ensure_horizon_flights(t0)
    pool2.mark_flights_pushed(f2)
    for af in pool2.active_flights.values():
        if af.sched_dt > nearest_end:
            af.assigned_pax = list(range(af.target_pax))
    fallback_nearest = pool2.build_next_batch(40, now_dt=t0)
    assert len(fallback_nearest) == 40
    assert all(item["bucket"] == "nearest" for item in fallback_nearest)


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
    tmp_pool.horizon_hours = 48
    tmp_pool.checkin_open_hours = 48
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
    assert snap["nearest_prob_pct"] == 70
    assert snap["future_prob_pct"] == 30
    assert snap["nearest_picked_total"] + snap["future_picked_total"] == expected_batch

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
    assert ev["bucket"] in ("nearest", "future")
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
    assert tf["bucket"] in ("nearest", "future")
