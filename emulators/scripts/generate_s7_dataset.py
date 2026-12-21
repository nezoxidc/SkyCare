#!/usr/bin/env python3
"""
Генератор реалистичного датасета поставщика данных DCS (имитация S7 Airlines) для SkyCare:
1. 100 000 реалистичных пассажиров (граждане РФ + иностранцы: KZ, BY, UZ, AM, KG, TR, DE, CN, AE, FR, US).
2. Расписание рейсов: 100 рейсов/сутки на 90 дней вперёд (9 000 рейсов) — JSON для отправки поставщиком DCS через HTTP API (`POST /api/v1/flights/import` с `X-Api-Key`).
3. Факты регистрации (посадочные талоны): ~200 пассажиров на рейс на завтра и послезавтра (40 000 регистраций)
   с валидными 60-символьными штрихкодами IATA Resolution 792 BCBP — JSON для потоковой отправки в HTTP API SkyCare.
"""
from __future__ import annotations

import argparse
import json
import random
import sys
import time
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent.parent
DEFAULT_OUT = BASE_DIR / "generated"

if str(BASE_DIR) not in sys.path:
    sys.path.insert(0, str(BASE_DIR))

from app.time_utils import MOSCOW_TZ, now_msk, now_msk_naive, parse_msk_naive

# --- Реалистичные словари по странам ---
RU_M_SURNAMES = [
    "IVANOV", "SMIRNOV", "KUZNETSOV", "POPOV", "VASILIEV", "PETROV", "SOKOLOV", "MIKHAILOV",
    "NOVIKOV", "FEDOROV", "MOROZOV", "VOLKOV", "ALEKSEEV", "LEBEDEV", "SEMENOV", "EGOROV",
    "PAVLOV", "KOZLOV", "STEPANOV", "NIKOLAEV", "ORLOV", "ANDREEV", "MAKAROV", "NIKITIN",
    "ZAKHAROV", "ZAITSEV", "SOLOVIEV", "BORISOV", "YAKOVLEV", "GRIGORIEV", "ROMANOV", "VOROBIEV",
    "SERGEEV", "KUZMIN", "FROLOV", "ALEKSANDROV", "DMITRIEV", "KOROLEV", "GUSEV", "KISELEV",
    "ILIN", "MAKSIMOV", "POLYAKOV", "SOROKIN", "VINOGRADOV", "KOVALEV", "BELOV", "MEDVEDEV",
    "ANTONOV", "TARASOV", "ZHUKOV", "BARANOV", "FILIPPOV", "KOMAROV", "DAVYDOV", "BELYAEV",
    "GERASIMOV", "BOGDANOV", "OSIPOV", "SIDOROV", "MATVEEV", "TITOV", "MARKOV", "MIRONOV",
]
RU_M_NAMES = [
    "ALEKSANDR", "SERGEY", "DMITRY", "ANDREY", "ALEKSEY", "MAKSIM", "EVGENY", "IVAN",
    "MIKHAIL", "ARTEM", "VLADIMIR", "NIKOLAY", "PAVEL", "ROMAN", "DENIS", "ANTON",
    "IGOR", "OLEG", "VIKTOR", "KIRILL", "KONSTANTIN", "NIKITA", "ILIA", "TIMUR",
]
RU_M_PATRONYMICS = [
    "ALEKSANDROVICH", "SERGEEVICH", "DMITRIEVICH", "ANDREEVICH", "ALEKSEEVICH", "IVANOVICH",
    "VLADIMIROVICH", "NIKOLAEVICH", "PAVLOVICH", "MIKHAILOVICH", "VIKTOROVICH", "IGOREVICH",
    "OLEGOVICH", "PETROVICH", "YURIEVICH", "GENNADIEVICH", "ANATOLIEVICH", "BORISOVICH",
]
RU_F_NAMES = [
    "ELENA", "OLGA", "NATALIA", "EKATERINA", "ANNA", "TATIANA", "MARIA", "IRINA",
    "SVETLANA", "YULIA", "ANASTASIA", "DARIA", "MARINA", "KSENIA", "VICTORIA", "POLINA",
    "ALINA", "KRISTINA", "VERA", "NADEZHDA", "LYUDMILA", "GALINA", "EVGENIA", "SOFIA",
]
RU_F_PATRONYMICS = [
    "ALEKSANDROVNA", "SERGEEVNA", "DMITRIEVNA", "ANDREEVNA", "ALEKSEEVNA", "IVANOVNA",
    "VLADIMIROVNA", "NIKOLAEVNA", "PAVLOVNA", "MIKHAILOVNA", "VIKTOROVNA", "IGOREVNA",
    "OLEGOVNA", "PETROVNA", "YURIEVNA", "GENNADIEVNA", "ANATOLIEVNA", "BORISOVNA",
]

INTL_PROFILES: dict[str, dict[str, list[str]]] = {
    "KZ": {
        "m_sur": ["AKHMETOV", "SULEIMENOV", "NURLANOV", "KASYMOV", "OMAROV", "ISAKOV", "BAIMUKHANOV", "ZHANIBEKOV"],
        "f_sur": ["AKHMETOVA", "SULEIMENOVA", "NURLANOVA", "KASYMOVA", "OMAROVA", "ISAKOVA", "BAIMUKHANOVA", "ZHANIBEKOVA"],
        "m_nam": ["NURLAN", "ARMAN", "TIMUR", "DANIYAR", "ASLAN", "RUSLAN", "ERLAN", "MURAT"],
        "f_nam": ["AIGERIM", "MADINA", "DINARA", "AIZHAN", "ALIYA", "SAULE", "KAMILA", "GULNAR"],
        "doc": ["INTL_PASSPORT"],
    },
    "BY": {
        "m_sur": ["KOVALCHUK", "SAVCHENKO", "MELNIK", "NOVIK", "KRAVCHENKO", "LUKASHEVICH", "ZHUK", "KLIMOVICH"],
        "f_sur": ["KOVALCHUK", "SAVCHENKO", "MELNIK", "NOVIK", "KRAVCHENKO", "LUKASHEVICH", "ZHUK", "KLIMOVICH"],
        "m_nam": ["DZMITRY", "ALIAKSEI", "SIARHEI", "ANDREI", "PAVEL", "IHOR", "MAKSIM", "VIKTAR"],
        "f_nam": ["VOLHA", "ALENA", "NATALLIA", "MARYIA", "HANNA", "IRYNA", "KATSIA", "DARIA"],
        "doc": ["INTL_PASSPORT"],
    },
    "UZ": {
        "m_sur": ["KARIMOV", "RAKHIMOV", "USMANOV", "YUSUPOV", "ABDULLAEV", "SHARIPOV", "ISMAILOV", "NAZAROV"],
        "f_sur": ["KARIMOVA", "RAKHIMOVA", "USMANOVA", "YUSUPOVA", "ABDULLAEVA", "SHARIPOVA", "ISMAILOVA", "NAZAROVA"],
        "m_nam": ["AZIZ", "BEKZOD", "FARRUKH", "JASUR", "SARDOR", "TEMUR", "ULUGBEK", "SHAVKAT"],
        "f_nam": ["DILNOZA", "MALIKA", "NIGORA", "SHAKHNOZA", "ZARNIGOR", "FERUZA", "LOLA", "MADINA"],
        "doc": ["INTL_PASSPORT"],
    },
    "TR": {
        "m_sur": ["YILMAZ", "KAYA", "DEMIR", "SAHIN", "CELIK", "YILDIZ", "OZTURK", "AYDIN"],
        "f_sur": ["YILMAZ", "KAYA", "DEMIR", "SAHIN", "CELIK", "YILDIZ", "OZTURK", "AYDIN"],
        "m_nam": ["MEHMET", "MUSTAFA", "AHMET", "ALI", "HUSEYIN", "HASAN", "MURAT", "EMRE"],
        "f_nam": ["FATMA", "AYSE", "EMINE", "HATICE", "ZEYNEP", "ELIF", "MERYEM", "DEFNE"],
        "doc": ["FOREIGN_PASSPORT"],
    },
    "DE": {
        "m_sur": ["MULLER", "SCHMIDT", "SCHNEIDER", "FISCHER", "WEBER", "MEYER", "WAGNER", "BECKER"],
        "f_sur": ["MULLER", "SCHMIDT", "SCHNEIDER", "FISCHER", "WEBER", "MEYER", "WAGNER", "BECKER"],
        "m_nam": ["LUKAS", "LEON", "PAUL", "JONAS", "FELIX", "MAXIMILIAN", "STEFAN", "THOMAS"],
        "f_nam": ["ANNA", "HANNAH", "LEA", "EMMA", "MIA", "SOPHIA", "LAURA", "JULIA"],
        "doc": ["FOREIGN_PASSPORT"],
    },
    "CN": {
        "m_sur": ["WANG", "LI", "ZHANG", "LIU", "CHEN", "YANG", "HUANG", "ZHAO"],
        "f_sur": ["WANG", "LI", "ZHANG", "LIU", "CHEN", "YANG", "HUANG", "ZHAO"],
        "m_nam": ["WEI", "FANG", "LEI", "JUN", "TAO", "MING", "CHAO", "HAO"],
        "f_nam": ["MEI", "LIN", "YAN", "XIN", "JING", "YING", "NA", "TING"],
        "doc": ["FOREIGN_PASSPORT"],
    },
    "AE": {
        "m_sur": ["ALMANSOORI", "ALMAKTOUM", "ALHASHIMI", "ALNUMAIMI", "ALMAZROUEI", "ALZAABI"],
        "f_sur": ["ALMANSOORI", "ALMAKTOUM", "ALHASHIMI", "ALNUMAIMI", "ALMAZROUEI", "ALZAABI"],
        "m_nam": ["OMAR", "RASHID", "KHALID", "SAEED", "TARIQ", "ZAYED"],
        "f_nam": ["AMINA", "FATIMA", "MARIAM", "NOORA", "SARA", "LAILA"],
        "doc": ["FOREIGN_PASSPORT"],
    },
    "AM": {
        "m_sur": ["GRIGORYAN", "HARUTYUNYAN", "SARGSYAN", "HOVHANNISYAN", "KHACHATRYAN", "HAKOBYAN"],
        "f_sur": ["GRIGORYAN", "HARUTYUNYAN", "SARGSYAN", "HOVHANNISYAN", "KHACHATRYAN", "HAKOBYAN"],
        "m_nam": ["ARMEN", "ARTUR", "DAVIT", "KAREN", "TIGRAN", "ARAM"],
        "f_nam": ["ANI", "LILIT", "MARIAM", "NARE", "SUSANNA", "TATEV"],
        "doc": ["INTL_PASSPORT"],
    },
}

CITIZENSHIP_WEIGHTS = [
    ("RU", 68), ("KZ", 8), ("BY", 6), ("UZ", 5), ("TR", 4), ("DE", 3), ("CN", 3), ("AE", 1.5), ("AM", 1.5)
]

INTL_DIAL_CODES: dict[str, str] = {
    "KZ": "+77",
    "BY": "+375",
    "UZ": "+998",
    "TR": "+90",
    "DE": "+49",
    "CN": "+86",
    "AE": "+971",
    "AM": "+374",
}

# Реалистичная маршрутная сеть S7 Airlines (хабы DME и OVB)
S7_ROUTES = [
    ("DME", "OVB"), ("OVB", "DME"), ("DME", "LED"), ("LED", "DME"), ("DME", "AER"), ("AER", "DME"),
    ("DME", "KZN"), ("KZN", "DME"), ("DME", "SVX"), ("SVX", "DME"), ("DME", "IKT"), ("IKT", "DME"),
    ("DME", "KGD"), ("KGD", "DME"), ("DME", "MRV"), ("MRV", "DME"), ("DME", "UFA"), ("UFA", "DME"),
    ("DME", "KUF"), ("KUF", "DME"), ("DME", "GOJ"), ("GOJ", "DME"), ("DME", "VOG"), ("VOG", "DME"),
    ("DME", "IST"), ("IST", "DME"), ("DME", "AYT"), ("AYT", "DME"), ("DME", "DXB"), ("DXB", "DME"),
    ("OVB", "IKT"), ("IKT", "OVB"), ("OVB", "VVO"), ("VVO", "OVB"), ("OVB", "KHV"), ("KHV", "OVB"),
    ("OVB", "KJA"), ("KJA", "OVB"), ("OVB", "LED"), ("LED", "OVB"), ("OVB", "AER"), ("AER", "OVB"),
    ("OVB", "ALA"), ("ALA", "OVB"), ("OVB", "TAS"), ("TAS", "OVB"), ("OVB", "PEK"), ("PEK", "OVB"),
    ("OVB", "DXB"), ("DXB", "OVB"), ("IKT", "VVO"), ("VVO", "IKT"), ("IKT", "PEK"), ("PEK", "IKT"),
]
AIRCRAFT_POOL = [("A320neo", 180), ("A321neo", 204), ("B737-800", 189), ("A320", 174), ("A321", 210)]
SEAT_LETTERS = ["A", "B", "C", "D", "E", "F"]
PNR_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"


def format_bcbp(surname: str, given: str, pnr: str, origin: str, dest: str,
                carrier: str, flight_digits: str, julian_day: int, seat: str, seq_num: int,
                phone: str | None = None) -> str:
    """Формирует 60-символьный штрихкод IATA Resolution 792 (формат M) + опциональный телефон пассажира."""
    full_name = f"{surname}/{given}"[:20].ljust(20)
    pnr_field = pnr[:7].ljust(7)
    carrier_field = carrier[:3].ljust(3)
    flight_field = flight_digits[:5].ljust(5)
    seat_field = seat.rjust(4, "0")[:4]
    seq_field = f"{seq_num:04d} "
    core = f"M1{full_name}E{pnr_field}{origin}{dest}{carrier_field}{flight_field}{julian_day:03d}Y{seat_field}{seq_field}000"
    if phone:
        return f"{core} TEL:{phone}"
    return core


def generate_passengers(count: int, rng: random.Random) -> list[dict]:
    countries = [c for c, _ in CITIZENSHIP_WEIGHTS]
    weights = [w for _, w in CITIZENSHIP_WEIGHTS]
    base_birth = date(1948, 1, 1)
    birth_span = (date(2016, 12, 31) - base_birth).days
    out: list[dict] = []

    for i in range(1, count + 1):
        country = rng.choices(countries, weights=weights, k=1)[0]
        gender = rng.choice(("M", "F"))
        birth = base_birth + timedelta(days=rng.randint(0, birth_span))

        if country == "RU":
            base_sur = rng.choice(RU_M_SURNAMES)
            surname = base_sur if gender == "M" else (base_sur + "A" if not base_sur.endswith("A") else base_sur)
            given = rng.choice(RU_M_NAMES if gender == "M" else RU_F_NAMES)
            patronymic = rng.choice(RU_M_PATRONYMICS if gender == "M" else RU_F_PATRONYMICS)
            doc_type = "RU_PASSPORT"
            series = 4000 + (i % 5900)
            number = 100000 + i
            doc_number = f"{series:04d}{number:06d}"
            phone = f"+79{10 + (i % 89):02d}{1000000 + (i * 7 % 8999999):07d}"
        else:
            prof = INTL_PROFILES[country]
            surname = rng.choice(prof["m_sur"] if gender == "M" else prof["f_sur"])
            given = rng.choice(prof["m_nam"] if gender == "M" else prof["f_nam"])
            patronymic = None
            doc_type = prof["doc"][0]
            doc_number = f"{country}{10000000 + i:08d}"
            dial = INTL_DIAL_CODES.get(country, "+44")
            phone = f"{dial}{100000000 + (i * 13 % 899999999):09d}"

        full_name = f"{surname} {given}" + (f" {patronymic}" if patronymic else "")
        out.append({
            "external_id": f"PAX-{i:06d}",
            "full_name": full_name,
            "surname": surname,
            "given_name": given,
            "patronymic": patronymic,
            "birth_date": birth.isoformat(),
            "gender": gender,
            "citizenship": country,
            "document_type": doc_type,
            "document_number": doc_number,
            "phone": phone,
            "email": f"{given.lower()}.{surname.lower()}.{i}@mail.skycare.test",
        })
    return out


def generate_flights(start_day: date, days: int, per_day: int, rng: random.Random) -> list[dict]:
    """100 рейсов в сутки на N дней вперёд (время вылета — МСК, Europe/Moscow)."""
    template = []
    for idx in range(per_day):
        origin, dest = S7_ROUTES[idx % len(S7_ROUTES)]
        aircraft, cap = AIRCRAFT_POOL[idx % len(AIRCRAFT_POOL)]
        hour = (idx * 24) // per_day
        minute = (idx * 17) % 60
        num_digits = f"{1001 + idx}"
        template.append((f"S7{num_digits}", num_digits, origin, dest, hour, minute, aircraft, cap))

    flights: list[dict] = []
    for day_offset in range(days):
        d = start_day + timedelta(days=day_offset)
        for fnum, _, origin, dest, hour, minute, aircraft, cap in template:
            sched = datetime(d.year, d.month, d.day, hour, minute, 0)
            flights.append({
                "flight_number": fnum,
                "carrier": "S7",
                "flight_date": d.isoformat(),
                "origin": origin,
                "destination": dest,
                "scheduled_departure": sched.isoformat(timespec="seconds"),
                "actual_departure": None,
                "aircraft_type": aircraft,
                "capacity": cap,
                "status": "scheduled",
            })
    return flights


def generate_check_ins(passengers: list[dict], flights: list[dict],
                       checkins_window_hours: int, pax_per_flight: int, rng: random.Random,
                       run_tag: str = "0042", now_msk_dt: datetime | None = None,
                       now_utc: datetime | None = None) -> list[dict]:
    """Регистрации строго на ближайшие вылеты в окне [now + 15 мин, now + window_hours] по МСК (~200 чел./рейс)."""
    if now_msk_dt is not None:
        ref_now = (
            now_msk_dt.astimezone(MOSCOW_TZ).replace(tzinfo=None, microsecond=0)
            if now_msk_dt.tzinfo is not None
            else now_msk_dt.replace(microsecond=0)
        )
    elif now_utc is not None:
        aware_utc = now_utc if now_utc.tzinfo is not None else now_utc.replace(tzinfo=timezone.utc)
        ref_now = aware_utc.astimezone(MOSCOW_TZ).replace(tzinfo=None, microsecond=0)
    else:
        ref_now = now_msk_naive()

    win_start = ref_now + timedelta(minutes=15)
    win_end = ref_now + timedelta(hours=max(1, checkins_window_hours))

    target_flights = [
        f for f in flights
        if win_start <= parse_msk_naive(f["scheduled_departure"]) <= win_end
    ]
    if not target_flights:
        # Запасной вариант для крошечных тестовых выборок (например, 2-3 рейса/сутки):
        # строго будущие рейсы по МСК, чтобы бэкенд не удалил их как вылетевшие
        upcoming = [f for f in flights if parse_msk_naive(f["scheduled_departure"]) > ref_now]
        upcoming.sort(key=lambda f: f["scheduled_departure"])
        target_flights = upcoming[: max(1, min(len(upcoming), 3))]

    # Сортируем целевые рейсы от самого ближайшего вылета к более поздним
    target_flights.sort(key=lambda f: f["scheduled_departure"])

    # Единый перемешанный пул уникальных пассажиров — один пассажир НЕ повторяется на разных рейсах
    total_pax = len(passengers)
    pax_pool = list(range(total_pax))
    rng.shuffle(pax_pool)
    pool_pos = 0

    check_ins: list[dict] = []
    evt_seq = 1

    for f in target_flights:
        remaining_pax = total_pax - pool_pos
        if remaining_pax <= 0:
            break
        n_pax = min(pax_per_flight, f["capacity"], remaining_pax)
        chosen_indices = pax_pool[pool_pos : pool_pos + n_pax]
        pool_pos += n_pax

        f_date = date.fromisoformat(f["flight_date"])
        sched_dt = parse_msk_naive(f["scheduled_departure"])
        mins_until_dep = max(1.0, (sched_dt - ref_now).total_seconds() / 60.0)
        julian = f_date.timetuple().tm_yday
        digits = f["flight_number"][2:]

        for seat_idx, p_idx in enumerate(chosen_indices):
            p = passengers[p_idx]
            row = (seat_idx // 6) + 1
            col = SEAT_LETTERS[seat_idx % 6]
            seat = f"{row}{col}"
            pnr = "".join(rng.choices(PNR_CHARS, k=6))
            checked_at = ref_now - timedelta(minutes=rng.randint(1, 180))
            barcode = format_bcbp(
                p["surname"], p["given_name"], pnr, f["origin"], f["destination"],
                f["carrier"], digits, julian, seat, seat_idx + 1, p.get("phone")
            )
            # Взвешенный ключ приоритета: чем ближе вылет, тем раньше событие идёт в поток,
            # с реалистичным перекрытием соседних рейсов
            priority = mins_until_dep + rng.expovariate(1.0 / 75.0)
            check_ins.append({
                "event_id": f"S7-EVT-{f['flight_date'].replace('-', '')}-{run_tag}-{evt_seq:07d}",
                "flight_number": f["flight_number"],
                "flight_date": f["flight_date"],
                "scheduled_departure": f["scheduled_departure"],
                "full_name": p["full_name"],
                "phone": p["phone"],
                "passenger": p,
                "pnr": pnr,
                "seat": seat,
                "compartment": "Y",
                "sequence_number": f"{seat_idx + 1:04d}",
                "barcode": barcode,
                "provider": "s7_dcs",
                "checked_in_at": checked_at.isoformat(timespec="seconds"),
                "_priority": round(priority, 2),
            })
            evt_seq += 1

    # Сортируем по взвешенному приоритету (ближайшие рейсы заполняются первыми, но естественно)
    check_ins.sort(key=lambda item: item["_priority"])
    for item in check_ins:
        item.pop("_priority", None)
    return check_ins


def generate_all(
    out_dir: Path = DEFAULT_OUT,
    passengers_count: int = 100_000,
    days: int = 90,
    flights_per_day: int = 100,
    checkins_days: int = 2,
    pax_per_flight: int = 200,
    seed: int = 42,
    checkins_window_hours: int = 48,
) -> dict:
    t0 = time.perf_counter()
    rng = random.Random(seed)
    out_dir.mkdir(parents=True, exist_ok=True)
    now_aware = now_msk()
    ref_now = now_aware.replace(tzinfo=None)
    start_day = ref_now.date()

    passengers = generate_passengers(passengers_count, rng)
    flights = generate_flights(start_day, days, flights_per_day, rng)
    check_ins = generate_check_ins(
        passengers,
        flights,
        checkins_window_hours,
        pax_per_flight,
        rng,
        run_tag=f"{seed % 10000:04d}",
        now_msk_dt=ref_now,
    )

    (out_dir / "passengers.json").write_text(json.dumps(passengers, ensure_ascii=False), encoding="utf-8")
    (out_dir / "flights.json").write_text(json.dumps(flights, ensure_ascii=False), encoding="utf-8")
    (out_dir / "check_ins.json").write_text(json.dumps(check_ins, ensure_ascii=False), encoding="utf-8")

    meta = {
        "generated_at": now_aware.isoformat(timespec="seconds"),
        "timezone": "Europe/Moscow",
        "start_date": start_day.isoformat(),
        "passengers_count": len(passengers),
        "flights_count": len(flights),
        "flights_days": days,
        "flights_per_day": flights_per_day,
        "check_ins_count": len(check_ins),
        "check_ins_window_hours": checkins_window_hours,
        "check_ins_days": checkins_days,
        "elapsed_sec": round(time.perf_counter() - t0, 2),
        "files": {
            "passengers": str(out_dir / "passengers.json"),
            "flights": str(out_dir / "flights.json"),
            "check_ins": str(out_dir / "check_ins.json"),
        },
    }
    (out_dir / "metadata.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    return meta


def main() -> None:
    ap = argparse.ArgumentParser(description="Генератор датасета S7 DCS для SkyCare")
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    ap.add_argument("--passengers", type=int, default=100_000)
    ap.add_argument("--days", type=int, default=90)
    ap.add_argument("--flights-per-day", type=int, default=100)
    ap.add_argument("--checkins-window-hours", type=int, default=48)
    ap.add_argument("--pax-per-flight", type=int, default=200)
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    meta = generate_all(
        out_dir=args.out,
        passengers_count=args.passengers,
        days=args.days,
        flights_per_day=args.flights_per_day,
        pax_per_flight=args.pax_per_flight,
        seed=args.seed,
        checkins_window_hours=args.checkins_window_hours,
    )
    print(json.dumps(meta, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
