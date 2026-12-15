# SkyCare Emulators — эмулятор DCS и шлюз уведомлений

Лёгкий Python-сервис (FastAPI + встроенная веб-панель), который работает строго по HTTP API с `skycare-backend` (без прямого доступа к БД):

1. **Эмулятор поставщика данных DCS (S7 Airlines)** (`/api/dcs/*` + CLI-скрипты `scripts/`) — генерация 100 000 пассажиров (РФ + иностранцы), расписания 100 рейсов/день на 90 дней (`flights.json` для загрузки сотрудником авиакомпании через `POST /api/v1/flights/import`), фактов регистрации (~200 пасс./рейс на завтра и послезавтра), потоковая отправка в `skycare-backend` (`POST /api/v1/integrations/dcs/check-ins`), ручная отправка произвольного JSON, проверка дублей (`409`) и нагрузочный тест.
2. **Шлюз SMS / Push-уведомлений** (`/api/notifications/*`) — принимает уведомления от `skycare-backend` (`POST /api/notifications/send`) при изменении задержки рейса или оформлении услуг, поддерживает симуляцию недоступности (`503`).

---

## Установка и запуск

```bash
cd skycare-emulators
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

### 1. Поставщик данных DCS (`/api/dcs`)
| Метод | Путь | Назначение |
|---|---|---|
| `GET` | `/api/dcs/status` | Состояние датасета (`generated/`), счётчики отправленных/дублей/ошибок, статус потока |
| `GET` | `/api/dcs/backend-snapshot` | Сводка статистики и последних регистраций через HTTP API `skycare-backend` |
| `POST` | `/api/dcs/dataset/generate` | Сгенерировать датасет (`passengers.json`, `flights.json`, `check_ins.json`) |
| `GET` | `/api/dcs/dataset/flights.json` | Скачать `flights.json` для загрузки сотрудником авиакомпании |
| `POST` | `/api/dcs/push/flights` | Загрузить расписание рейсов в `skycare-backend` (`POST /api/v1/flights/import`, требуется `airline_token`) |
| `POST` | `/api/dcs/stream/start` | Запустить фоновый поток регистраций (`interval_sec=3.0`, `jitter_sec=1.0`, `target_url`, `api_key`) |
| `POST` | `/api/dcs/stream/stop` | Остановить поток |
| `POST` | `/api/dcs/send-one` | Отправить 1 регистрацию из датасета или произвольный `custom_payload` JSON |
| `POST` | `/api/dcs/send-duplicate` | Повторно отправить последнюю регистрацию для проверки `409 DUPLICATE_CHECK_IN` |
| `POST` | `/api/dcs/load-test` | Нагрузочный тест (`count`, `concurrency`) с замером RPS и latency p50/p95/p99 |

### 2. Шлюз SMS / Push-уведомлений (`/api/notifications`)
| Метод | Путь | Назначение |
|---|---|---|
| `GET` | `/api/notifications` | Список принятых уведомлений и флаг `simulate_unavailable` |
| `POST` | `/api/notifications/send` | Принять уведомление (`channel`, `recipient`, `message`, `flight_number`, `case_id`) |
| `PUT` | `/api/notifications/settings` | Включить/выключить симуляцию сбоя (`503`) |

### CLI-скрипты S7 DCS
```bash
# Генерация 100 000 пассажиров, 9 000 рейсов (100/день × 90 дней), ~38 000 регистраций
python scripts/generate_s7_dataset.py

# Потоковая эмуляция (опционально с предварительной загрузкой расписания токеном сотрудника авиакомпании)
python scripts/stream_s7_emulator.py --target http://127.0.0.1:8080 --interval 3.0 --jitter 1.0

# Нагрузочный прогон
python scripts/stream_s7_emulator.py --target http://127.0.0.1:8080 --burst --limit 20000 --concurrency 12
```

### Служебные
- `GET /api/logs` / `DELETE /api/logs` — журнал входящих HTTP-запросов.
- `POST /api/reset` — сброс журнала и уведомлений.
