# SkyCare Emulators — эмуляторы внешних систем

Отдельный лёгкий Python-сервис (FastAPI + встроенная веб-панель), который эмулирует четыре внешние системы для проекта SkyCare:

1. **Онлайн-табло аэропорта / система авиакомпании** (`/api/board/*`) — отдаёт статус, время и причину задержки рейсов.
2. **Система отеля (PMS — Property Management System)** (`/api/pms/*`) — управляет квотами номеров, принимает запросы на бронирование и отмену.
3. **Служба трансфера / агрегатор такси** (`/api/transfer/*`) — принимает списки пассажиров, автоматически подбирает транспорт по числу людей (такси / минивэн / микроавтобус / автобус) и ведёт статусы подачи.
4. **Эмулятор регистрации пассажиров S7 DCS** (`/api/dcs/*` + CLI-скрипты `scripts/`) — генерация 100 000 пассажиров (РФ + иностранцы), расписания 100 рейсов/день на 90 дней, фактов регистрации (~200 пасс./рейс на завтра и послезавтра), потоковая отправка в `backend` с настраиваемым интервалом (по умолчанию 3 с ± рандомизация), ручная отправка произвольного JSON и проверка дублей (`409`), нагрузочный тест на 20 000 регистраций/сутки.

OpenAPI 3.0.3 YAML спецификация эмуляторов: [../docs/skycare-emulators-openapi.yaml](../docs/skycare-emulators-openapi.yaml).

Стартовые демо-данные синхронизированы с `skycare-backend` (`DemoDataLoader.java`): рейсы `SU1234` (`FL-1001`), `SU1500` (`FL-1002`), `SU2100` (`FL-1003`) и `SU123` (`FL-1004`) на `2026-10-20`, а также отели `HT-01` «Аэро Плаза» (квота 5) и `HT-02` «Скай Инн Пулково» (квота 3).

---

## Установка и запуск

```bash
cd emulators
python -m venv .venv
# Windows PowerShell:
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt

# Запуск сервиса на порту 8081:
uvicorn app.main:app --host 127.0.0.1 --port 8081 --reload
```

После запуска:
- **Веб-панель управления:** http://127.0.0.1:8081/
- **Swagger UI (интерактивное API):** http://127.0.0.1:8081/docs
- **Healthcheck:** http://127.0.0.1:8081/health

### Запуск тестов

```bash
pytest -v
```

---

## Основные эндпоинты

### 1. Онлайн-табло аэропорта (`/api/board`)
| Метод | Путь | Назначение |
|---|---|---|
| `GET` | `/api/board/flights` | Список рейсов (фильтры: `date`, `status`, `airport`) |
| `GET` | `/api/board/flights/{flight_ref}` | Статус, время и причина задержки по `FL-1001`, `SU1234` или `SU-123` |
| `POST` | `/api/board/flights` | Добавить новый рейс на табло |
| `PATCH` | `/api/board/flights/{flight_ref}/delay` | Изменить задержку (`delay_minutes` / `delay_hours` / `actual_departure`) и причину |
| `POST` | `/api/board/flights/{flight_ref}/reset` | Сбросить задержку (вернуть в расписание) |
| `PUT` | `/api/board/settings` | Включить/выключить симуляцию сбоя (`503`) |

### 2. Система отеля — PMS (`/api/pms`)
| Метод | Путь | Назначение |
|---|---|---|
| `GET` | `/api/pms/hotels` | Список гостиниц-партнёров и квот |
| `GET` | `/api/pms/hotels/{hotel_id}/quota?date=2026-10-20` | Квота конкретного отеля на дату |
| `PUT` | `/api/pms/hotels/{hotel_id}/quota` | Изменить общую квоту (`total`) |
| `POST` | `/api/pms/bookings` | Забронировать номер из квоты (`200 OK` или `409 NO_QUOTA`) |
| `GET` | `/api/pms/bookings` | Список броней |
| `DELETE` | `/api/pms/bookings/{booking_ref}` | Отменить бронь и вернуть номер в квоту |
| `PUT` | `/api/pms/settings` | Симуляция переполнения квоты (`409`) или сбоя (`503`) |

### 3. Служба трансфера (`/api/transfer`)
| Метод | Путь | Назначение |
|---|---|---|
| `POST` | `/api/transfer/dispatch` | Передать список пассажиров для подачи машины/автобуса |
| `GET` | `/api/transfer/orders` | Список заявок диспетчерской |
| `GET` | `/api/transfer/orders/{order_id}` | Детали заявки и список пассажиров |
| `POST` | `/api/transfer/orders/{order_id}/passengers` | Добавить пассажира в заявку (с авто-увеличением класса транспорта) |
| `PATCH` | `/api/transfer/orders/{order_id}/status` | Сменить статус (`accepted` → `dispatched` → `arrived` → `completed` / `cancelled`) |
| `DELETE` | `/api/transfer/orders/{order_id}` | Отменить заявку |
| `PUT` | `/api/transfer/settings` | Симуляция дефицита машин (`409`) или сбоя (`503`) |

### 4. Эмулятор регистрации пассажиров S7 DCS (`/api/dcs`)
| Метод | Путь | Назначение |
|---|---|---|
| `GET` | `/api/dcs/status` | Состояние датасета (`generated/`), счётчики отправленных/дублей/ошибок, статус потока |
| `POST` | `/api/dcs/dataset/generate` | Сгенерировать датасет (`passengers.json`, `flights.json`, `check_ins.json`, `seed_postgres.sql`) |
| `POST` | `/api/dcs/push/flights` | Загрузить расписание рейсов в `skycare-backend` батчами |
| `POST` | `/api/dcs/stream/start` | Запустить фоновый поток регистраций (`interval_sec=3.0`, `jitter_sec=1.0`, `target_url`, `api_key`) |
| `POST` | `/api/dcs/stream/stop` | Остановить поток |
| `POST` | `/api/dcs/send-one` | Отправить 1 регистрацию из датасета **или произвольный `custom_payload` JSON** (для ручной проверки) |
| `POST` | `/api/dcs/send-duplicate` | Повторно отправить последнюю регистрацию для демонстрации `409 DUPLICATE_CHECK_IN` |
| `POST` | `/api/dcs/load-test` | Нагрузочный тест (`count`, `concurrency`) с замером RPS и latency p50/p95/p99 |

#### CLI-скрипты S7 DCS
```bash
# Генерация 100 000 пассажиров, 9 000 рейсов (100/день × 90 дней), ~37 720 регистраций + seed_postgres.sql
python scripts/generate_s7_dataset.py

# Потоковая эмуляция (раз в 3 сек ± 1 сек рандомизации; для ~20 000/сутки можно задать --interval 4.3)
python scripts/stream_s7_emulator.py --target http://127.0.0.1:8080 --sync-flights --interval 3.0 --jitter 1.0

# Нагрузочный прогон (проверка пропускной способности >= 20 000 регистраций/сутки)
python scripts/stream_s7_emulator.py --target http://127.0.0.1:8080 --sync-flights --burst --limit 20000 --concurrency 12
```

### Служебные
- `GET /api/logs` / `DELETE /api/logs` — журнал входящих HTTP-запросов ко всем трём эмуляторам.
- `POST /api/reset` — полный сброс данных в исходное демо-состояние.

---

## Тест-клиент API (`static/demo-tester.js`)

Внизу левой панели есть незаметная кнопка **«Тест-клиент API (демо)»**, позволяющая отправлять реальные HTTP-запросы в эмуляторы прямо из браузера (пока не подключён `skycare-backend`).

Чтобы полностью убрать тест-клиент:
1. Удалите файл `static/demo-tester.js`.
2. Удалите строку `<script src="/static/demo-tester.js"></script>` в конце `static/index.html`.
