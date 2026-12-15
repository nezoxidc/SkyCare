#!/usr/bin/env python3
"""
Потоковый эмулятор поставщика данных S7 DCS.
Режимы работы:
1. Потоковый (по умолчанию): отправляет события регистрации в SkyCare API с заданной частотой
   (по умолчанию раз в 3 секунды ± джиттер).
2. Нагрузочный (--burst): максимально быстро прогоняет N регистраций (например, 20 000)
   в несколько потоков и выводит статистику пропускной способности и задержек (p50/p95/p99).
"""
from __future__ import annotations

import argparse
import asyncio
import json
import random
import statistics
import time
from collections import Counter
from pathlib import Path

import httpx

BASE_DIR = Path(__file__).resolve().parent.parent
GEN_DIR = BASE_DIR / "generated"


async def sync_flights(client: httpx.AsyncClient, target: str, airline_token: str, flights_path: Path) -> None:
    if not airline_token:
        raise SystemExit("Для загрузки расписания (--sync-flights) требуется --airline-token (Bearer-токен роли airline_staff).")
    flights = json.loads(flights_path.read_text(encoding="utf-8"))
    chunk_size = 500
    total_saved = 0
    t0 = time.perf_counter()
    auth_headers = {"Authorization": f"Bearer {airline_token}", "Content-Type": "application/json"}
    for i in range(0, len(flights), chunk_size):
        chunk = flights[i : i + chunk_size]
        r = await client.post(f"{target}/api/v1/flights/import", json={"flights": chunk}, headers=auth_headers)
        r.raise_for_status()
        total_saved += r.json().get("imported_count", len(chunk))
    print(f"[FLIGHTS] Отправлено {total_saved} рейсов за {time.perf_counter() - t0:.2f} с")


async def run_stream(
    target: str,
    api_key: str,
    airline_token: str | None,
    interval: float,
    jitter: float,
    limit: int,
    sync: bool,
    burst: bool,
    concurrency: int,
    data_dir: Path,
) -> None:
    check_ins_path = data_dir / "check_ins.json"
    flights_path = data_dir / "flights.json"
    if not check_ins_path.exists():
        raise SystemExit(f"Не найден {check_ins_path}. Сначала запустите scripts/generate_s7_dataset.py")

    headers = {"X-Api-Key": api_key, "Content-Type": "application/json"}
    check_ins = json.loads(check_ins_path.read_text(encoding="utf-8"))
    if limit > 0:
        check_ins = check_ins[:limit]

    async with httpx.AsyncClient(timeout=30.0, trust_env=False, limits=httpx.Limits(max_connections=max(20, concurrency * 2))) as client:
        if sync and flights_path.exists():
            await sync_flights(client, target, airline_token or "", flights_path)

        if not burst:
            print(f"[STREAM] Старт потока в {target}: {len(check_ins)} событий, интервал {interval}s ± {jitter}s")
            sent = 0
            for item in check_ins:
                t0 = time.perf_counter()
                try:
                    r = await client.post(f"{target}/api/v1/integrations/dcs/check-ins", json=item, headers=headers)
                    ms = (time.perf_counter() - t0) * 1000
                    sent += 1
                    pax = item.get("passenger") or {}
                    pax_name = item.get("full_name") or f"{pax.get('surname', '')} {pax.get('given_name', '')}".strip() or "?"
                    pax_phone = item.get("phone") or pax.get("phone") or "—"
                    print(
                        f"[{sent}/{len(check_ins)}] HTTP {r.status_code} ({ms:.1f} ms) | "
                        f"{item['flight_number']} {item['flight_date']} | "
                        f"{pax_name} ({pax_phone}) | PNR={item['pnr']}"
                    )
                except Exception as exc:
                    print(f"[ERROR] {exc}")
                delay = max(0.05, interval + random.uniform(-jitter, jitter))
                await asyncio.sleep(delay)
            return

        # --- Нагрузочный режим (--burst) ---
        print(f"[BURST] Старт нагрузочного прогона: {len(check_ins)} регистраций, concurrency={concurrency}")
        sem = asyncio.Semaphore(concurrency)
        latencies: list[float] = []
        statuses: Counter[str] = Counter()
        started = time.perf_counter()

        async def send_one(payload: dict) -> None:
            async with sem:
                t0 = time.perf_counter()
                try:
                    r = await client.post(f"{target}/api/v1/integrations/dcs/check-ins", json=payload, headers=headers)
                    statuses[str(r.status_code)] += 1
                    latencies.append((time.perf_counter() - t0) * 1000)
                except Exception as exc:
                    statuses[f"ERR:{type(exc).__name__}"] += 1

        # Запускаем чанками по 1000, чтобы печатать прогресс и не раздувать список корутин
        for i in range(0, len(check_ins), 1000):
            batch = check_ins[i : i + 1000]
            await asyncio.gather(*(send_one(x) for x in batch))
            done = i + len(batch)
            elapsed = time.perf_counter() - started
            print(f"  прогресс: {done}/{len(check_ins)} ({done / elapsed:.1f} req/s) | коды={dict(statuses)}")

        total_sec = time.perf_counter() - started
        latencies.sort()
        p50 = latencies[int(len(latencies) * 0.50)] if latencies else 0
        p95 = latencies[int(len(latencies) * 0.95)] if latencies else 0
        p99 = latencies[int(len(latencies) * 0.99)] if latencies else 0
        mean_ms = statistics.mean(latencies) if latencies else 0

        report = {
            "total_sent": len(check_ins),
            "elapsed_sec": round(total_sec, 2),
            "throughput_rps": round(len(check_ins) / total_sec, 1) if total_sec else 0,
            "daily_capacity_estimate": int((len(check_ins) / total_sec) * 86400) if total_sec else 0,
            "status_codes": dict(statuses),
            "latency_ms": {"avg": round(mean_ms, 2), "p50": round(p50, 2), "p95": round(p95, 2), "p99": round(p99, 2)},
        }
        print("\n=== ИТОГ НАГРУЗОЧНОГО ТЕСТА ===")
        print(json.dumps(report, ensure_ascii=False, indent=2))


def main() -> None:
    ap = argparse.ArgumentParser(description="Потоковый эмулятор регистраций S7 DCS")
    ap.add_argument("--target", default="http://127.0.0.1:8080")
    ap.add_argument("--api-key", default="skycare-dcs-demo-key")
    ap.add_argument("--airline-token", default=None, help="Bearer-токен сотрудника авиакомпании (требуется для --sync-flights)")
    ap.add_argument("--interval", type=float, default=3.0, help="Интервал между отправками (сек), по умолчанию 3.0")
    ap.add_argument("--jitter", type=float, default=1.0, help="Случайный разброс (±сек)")
    ap.add_argument("--limit", type=int, default=0, help="Ограничить число событий (0 = все)")
    ap.add_argument("--sync-flights", action="store_true", help="Сначала загрузить расписание рейсов через POST /api/v1/flights/import")
    ap.add_argument("--burst", action="store_true", help="Режим нагрузочного тестирования без пауз")
    ap.add_argument("--concurrency", type=int, default=12, help="Параллельность в режиме --burst")
    ap.add_argument("--data-dir", type=Path, default=GEN_DIR)
    args = ap.parse_args()

    asyncio.run(
        run_stream(
            target=args.target.rstrip("/"),
            api_key=args.api_key,
            airline_token=args.airline_token,
            interval=args.interval,
            jitter=args.jitter,
            limit=args.limit,
            sync=args.sync_flights,
            burst=args.burst,
            concurrency=args.concurrency,
            data_dir=args.data_dir,
        )
    )


if __name__ == "__main__":
    main()
