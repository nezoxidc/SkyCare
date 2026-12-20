# SkyCare — архитектура БД (PostgreSQL 16)

- SQL-скрипт инициализации: [`schema.sql`](./schema.sql) (идентичен [`docker/postgres/init.sql`](../../docker/postgres/init.sql))
- Диаграмма для dbdiagram.io: [`schema.dbml`](./schema.dbml)

## Структура (9 таблиц, однословные имена)

- **`dictionaries`** (4 таблицы) — справочники и размещение в отелях:
  - `airlines` — авиакомпании (уникальный `iata_code`, контакты).
  - `airports` — аэропорты (уникальный `iata_code`, город, `timezone` для расчёта порогов ФАП-82).
  - `users` — учётные записи персонала (`airline_staff` | `admin`, опциональная привязка `airline_id`).
  - `hotels` — бронирования/размещения пассажиров в отелях (`pass_id -> data.passes`, `hotel_check_in`, `hotel_check_out`, `hotel_status`, реквизиты отеля и партнёра).
- **`data`** (5 таблиц) — операционные данные:
  - `flights` — рейсы (авиакомпания, аэропорты вылета/прилёта, плановое/фактическое время, статус).
  - `delays` — история задержек рейсов (`flight_id`, `delay_minutes`, `new_departure_time`, `reason`, `recorded_by`).
  - `passes` — посадочные талоны пассажиров (`flight_id`, `pnr`, `full_name`, `phone`, `seat_number`, `barcode`, `scanned_at`).
  - `baggage` — багаж и хранение (`pass_id`, `tag_number`, `weight_kg`, `baggage_type`, `status`, `checked_in_at`, `checked_out_at`, `storage_status`).
  - `transfers` — трансферы пассажиров (`pass_id`, `airport_iata`, `direction`, маршрут, время, `vehicle_number`, `capacity`, `status`, `transfer_status`).

### Ключевые решения
- `data.passes` является центральной сущностью пассажира на рейсе и содержит только данные посадочного талона (`flight_id`, `pnr`, `full_name`, `phone`, `seat_number`, `barcode`, `scanned_at`); услуги и сущности пассажира (`dictionaries.hotels`, `data.transfers`, `data.baggage`) ссылаются на `data.passes(id)` через `pass_id` с `ON DELETE CASCADE`.
- Права по ФАП-82 вычисляются по `data.flights` + `data.delays` + `dictionaries.airports.timezone`.
- Связь между `data.delays` и `data.passes` не дублируется — обе таблицы связаны через `data.flights`.
- Хранение багажа ведётся непосредственно в `data.baggage` (`checked_in_at`, `checked_out_at`, `storage_status`) без отдельной таблицы ячеек.
- В DDL-скрипте таблицы `data.flights` и `data.passes` создаются до `dictionaries.hotels` для соблюдения внешнего ключа `dictionaries.hotels.pass_id -> data.passes(id)`.
- Триггер `trg_delays_sync_flight` автоматически синхронизирует `data.flights.actual_departure` и `data.flights.status` при добавлении записи в `data.delays`.
- При инициализации заполняются только системные справочники (`dictionaries.airlines` — 6, `dictionaries.airports` — 26, `dictionaries.users` — `airline` и `admin`); операционные таблицы и `dictionaries.hotels` остаются пустыми.

## ER-диаграмма

```mermaid
erDiagram
    airlines ||--o{ users : employs
    airlines ||--o{ flights : operates
    airports ||--o{ flights : departure
    airports ||--o{ flights : arrival
    users ||--o{ delays : records
    flights ||--o{ delays : has
    flights ||--o{ passes : carries
    passes ||--o{ hotels : accommodates
    passes ||--o{ transfers : assigns
    passes ||--o{ baggage : owns
```
