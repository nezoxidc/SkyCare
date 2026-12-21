from datetime import datetime, timedelta
import random

from fastapi.testclient import TestClient

from app.main import app
from app.rolling_pool import RollingPoolManager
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
