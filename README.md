# SkyCare — платформа помощи пассажирам при задержке рейса

**SkyCare** автоматизирует расчёт и выдачу положенных по ФАП-82 п. 99 услуг (гостиница, трансфер, камера хранения багажа) при задержке авиарейсов, принимает поток регистраций и расписание от поставщика DCS (`S7 DCS`) в базу PostgreSQL 16 (9 таблиц), рассылает мгновенные уведомления пассажирам через Telegram-бота (`SkyCareHelper`) и предоставляет веб-кабинеты для пассажиров, сотрудников авиакомпании и администраторов.

---

## Структура репозитория

```text
SkyCare/
├── android/              # Мобильное приложение пассажира (Android / Kotlin)
├── backend/              # Java 21 / Spring Boot 3 REST API + PostgreSQL 16 (data.*, dictionaries.*)
├── frontend/             # Веб-платформа (SPA + Nginx 1.27, auth_request gate для эмуляторов)
├── emulators/            # FastAPI-эмуляторы (DCS со скользящим пулом 42 500 пасс., PMS, трансферы, багаж, SMS, штрихкоды)
├── bot/                  # FastAPI-шлюз уведомлений + интерактивный Telegram-бот SkyCareHelper (и адаптер MAX)
├── docker/postgres/      # Идемпотентная инициализация 9 таблиц PostgreSQL (init.sql)
├── docs/                 # OpenAPI 3.0.3 (skycare.yaml, emulators.yaml), схема БД (schema.sql, schema.dbml), C4/C2
├── docker-compose.yml    # Единый стек из 5 сервисов: postgres + backend + emulators + bot + frontend
├── .env.example          # Шаблон переменных окружения (секреты не хранятся в git)
└── .github/workflows/    # CI (Docker Compose, Maven tests, pytest) и деплой
```

---

## Архитектура и стек

| Компонент | Технологии | Порт | Назначение |
| :--- | :--- | :---: | :--- |
| **PostgreSQL** ([`docker/postgres/`](docker/postgres/init.sql)) | PostgreSQL 16 Alpine (`TZ=Europe/Moscow`) | `5433` → `5432` | 9 таблиц в 2 схемах: `dictionaries` (`airlines`, `airports`, `users`, `hotels`) и `data` (`flights`, `delays`, `passes`, `baggage`, `transfers`) |
| **Backend** ([`backend/`](backend/README.md)) | Java 21, Spring Boot 3.3, Spring JDBC, Springdoc OpenAPI | `8080` | Права ФАП-82, скан BCBP / вход `PNR + фамилия`, 90-дневный календарь рейсов с пагинацией, автоочистка вылетевших рейсов (МСК), pluggable SPI уведомлений, прокси штрихкодов |
| **Emulators** ([`emulators/`](emulators/README.md)) | Python 3.12, FastAPI, Uvicorn, httpx, Pillow/PDF417/QR/Aztec | `127.0.0.1:8081` *(закрыт снаружи; доступ через `/emulators-gate/` из `/admin`)* | Скользящий пул `42 500` пассажиров на 90 дней расписания, эмуляторы отелей (PMS), трансферов, камеры хранения, SMS-шлюз и генератор штрихкодов |
| **Bot Gateway** ([`bot/`](bot/README.md)) | Python 3.12, FastAPI, SQLite (`skycare_bot_data`) | внутренний `8090` | Интерактивный Telegram-бот `SkyCareHelper` (подписка по `PNR + фамилия`, мгновенные push через `POST /webhook/notify`) и адаптер MAX |
| **Frontend** ([`frontend/`](frontend/README.md)) | HTML5/CSS3/ES6+ SPA, Nginx 1.27 | `${FRONTEND_PORT:-8082}` → `80` | Кабинет пассажира (`/passenger`), кабинет авиакомпании (`/airline`), админ-панель (`/admin`, `/admin/flights`, `/admin/passes`, `/admin/barcodes`) |

---

## Быстрый запуск (Docker Compose)

1. Скопируйте шаблон переменных окружения и задайте свои значения:

```bash
cp .env.example .env
# Задайте DB_PASSWORD, SKYCARE_DCS_API_KEY, SWAGGER_PASSWORD, TELEGRAM_BOT_TOKEN (опционально)
```

2. Поднимите стек из 5 сервисов:

```bash
docker compose up -d --build
```

3. После запуска доступны:

- **Веб-платформа SkyCare:** `http://localhost:8082/`
- **Кабинет пассажира:** `http://localhost:8082/passenger`
- **Вход сотрудников (`admin` / `airline`):** `http://localhost:8082/login`
- **Эмуляторы (только из `/admin` по кнопке «Открыть эмуляторы»):** `http://localhost:8082/emulators-gate/`
- **Backend Swagger UI (HTTP Basic Auth):** `http://localhost:8080/swagger-ui.html`
- **Проверка здоровья БД:** `http://localhost:8080/health/db`
- **OpenAPI и диаграммы:** [`docs/skycare.yaml`](docs/skycare.yaml), [`docs/emulators.yaml`](docs/emulators.yaml), [`docs/db/schema.sql`](docs/db/schema.sql), [`docs/db/schema.dbml`](docs/db/schema.dbml), [`docs/architecture/SkyCare_C4_context.drawio`](docs/architecture/SkyCare_C4_context.drawio), [`docs/architecture/SkyCare_C2_container.drawio`](docs/architecture/SkyCare_C2_container.drawio)

---

## Учётные записи по умолчанию (профиль `demo`)

Пароли `admin` и `airline` переопределяются через `.env` (`SKYCARE_ADMIN_PASSWORD`, `SKYCARE_AIRLINE_PASSWORD`):

| Логин | Пароль по умолчанию | Роль | Назначение |
| :--- | :--- | :--- | :--- |
| `admin` | `skycare_admin` | `admin` | Обзор, 90-дневный календарь рейсов (read-only), неограниченный поиск посадочных, генератор штрихкодов, доступ в `/emulators-gate/` |
| `airline` | `skycare_airline` | `airline_staff` | 90-дневный календарь рейсов, ввод/изменение задержек (`PATCH /api/v1/flights/{id}/delay`), список пассажиров рейса |
| `s7dcs` | `demo` | `dcs_provider` | Поставщик DCS: загрузка расписания (`POST /api/v1/flights`, `/import`) и посадочных (также по `X-Api-Key`) |
| `terminal` | `demo` | `passenger_terminal` | Авторизация веб-кабинета пассажира, мобильного сканера и Telegram-бота |

---

## Автотесты и CI

```bash
# Backend (81 unit / architecture / Spring Boot тест)
cd backend && mvn test

# Emulators (20 pytest тестов: партнёры, DCS, скользящий пул 42.5k, штрихкоды)
cd emulators && pytest -q

# Bot Gateway (9 pytest тестов: standby, webhook push, SQLite, 401/404 обработка)
cd bot && pytest -q

# Валидация docker-compose.yml
docker compose config -q
```

Документация по модулям:
- [`backend/README.md`](backend/README.md) и [`backend/ENDPOINTS.md`](backend/ENDPOINTS.md)
- [`emulators/README.md`](emulators/README.md)
- [`bot/README.md`](bot/README.md)
- [`frontend/README.md`](frontend/README.md)
