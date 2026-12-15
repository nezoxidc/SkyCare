# SkyCare — архитектура БД (PostgreSQL 16)

- SQL-скрипт инициализации: [`schema.sql`](./schema.sql)
- Диаграмма для dbdiagram.io: [`schema.dbml`](./schema.dbml)

## Структура (10 таблиц, однословные имена)

- **`dictionaries`** — справочники и стационарные ресурсы: `airlines`, `airports`, `users`, `hotels`, `cells`.
- **`data`** — операционные данные: `flights`, `delays`, `passes`, `transfers`, `baggage`.

### Ключевые решения
- `passes` содержит только факты посадочного талона (пассажир, телефон, место, `pnr`, `barcode`, `event_id`, `scanned_at`) и ссылки на отель/трансфер; права по ФАП-82 рассчитываются по `flights` + `delays` + `airports.timezone`.
- Связь между `delays` и `passes` не дублируется — обе таблицы связаны через `flights`.
- Уведомления отправляются через внешний шлюз без хранения в отдельной таблице БД.
- Из `baggage` убран избыточный `flight_id` (3НФ), добавлена защита от двойного занятия ячейки (`uq_baggage_active_cell`) и триггер синхронизации `cells.status`.
- Триггер `trg_delays_sync_flight` автоматически обновляет `flights.actual_departure` и `flights.status` при добавлении записи в `delays`.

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
    transfers ||--o{ passes : assigns
    hotels ||--o{ passes : hosts
    passes ||--o{ baggage : owns
    cells ||--o{ baggage : stores
```
