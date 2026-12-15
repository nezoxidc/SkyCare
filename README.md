# SkyCare — платформа помощи пассажирам при задержке рейса

**SkyCare** автоматизирует расчёт и выдачу положенных по ФАП-82 п. 99 услуг (отель, трансфер, камера хранения) при задержке авиарейсов, принимает поток регистраций от поставщиков DCS (`S7 DCS` / `Astra DCS`) в общую базу PostgreSQL и предоставляет веб-кабинеты для пассажиров, сотрудников авиакомпании и партнёров.

---

## Структура репозитория

```text
SkyCare/
├── backend/              # Java 21 / Spring Boot 3 REST API + PostgreSQL (data.*, dictionaries.*)
├── frontend/             # Веб-платформа (SPA + Nginx) с личными кабинетами и интеграцией API
├── emulators/            # FastAPI-эмуляторы внешних систем (S7 DCS, табло, PMS отеля, трансфер)
├── docs/                 # OpenAPI 3.0.3 YAML спецификации DCS Ingest и эмуляторов
├── docker-compose.yml    # Единый стек: backend + emulators + frontend
├── .env.example          # Шаблон параметров подключения к PostgreSQL (секреты не хранятся в git)
└── .github/workflows/    # CI (Docker Compose, Maven tests, pytest) и manual deploy
```

---

## Архитектура и стек

| Компонент | Технологии | Порт | Назначение |
| :--- | :--- | :---: | :--- |
| **Backend** ([`backend/`](backend/README.md)) | Java 21, Spring Boot 3.3, Spring JDBC, PostgreSQL 16, Springdoc OpenAPI | `8080` | Расчёт прав ФАП-82, сканирование BCBP, приём DCS (`/api/v1/integrations/dcs/*`), табло рейсов, журнал и отчёты операций |
| **Emulators** ([`emulators/`](emulators/README.md)) | Python 3.12, FastAPI, Uvicorn, httpx, Pydantic | `8081` | Генератор датасета S7 (100 000 пассажиров, 9 000 рейсов, ~37 700 регистраций), потоковая отправка, нагрузочный тест, эмуляторы табло/PMS/трансфера |
| **Frontend** ([`frontend/`](frontend/README.md)) | HTML5/CSS3/ES6+ SPA, Nginx 1.27 | `8082` | Кабинет пассажира по посадочному талону и рабочие места персонала (админ, авиакомпания, отель, водитель, камера хранения) |
| **Database** | PostgreSQL 16 (схемы `data` и `dictionaries`) | из `.env` | Хранение рейсов, задержек, пассажиров, посадочных талонов, броней отелей, трансферов и ячеек хранения |

---

## Быстрый запуск (Docker Compose)

1. Скопируйте шаблон переменных окружения и укажите параметры подключения к базе PostgreSQL:

```bash
cp .env.example .env
# Заполните DB_HOST, DB_PORT, DB_NAME, DB_USER, DB_PASSWORD в .env
```

2. Поднимите все три сервиса:

```bash
docker compose up -d --build
```

3. После запуска сервисы доступны в браузере:

- **Веб-платформа SkyCare:** `http://localhost:8082/`
- **Backend Swagger UI:** `http://localhost:8080/swagger-ui.html`
- **Проверка подключения к БД:** `http://localhost:8080/health/db`
- **Панель эмуляторов (S7 DCS / Табло / PMS / Трансфер):** `http://localhost:8081/`
- **Swagger эмуляторов:** `http://localhost:8081/docs`
- **OpenAPI YAML спецификации:** [`docs/skycare-dcs-ingest-openapi.yaml`](docs/skycare-dcs-ingest-openapi.yaml), [`docs/skycare-emulators-openapi.yaml`](docs/skycare-emulators-openapi.yaml)

---

## Демо-учётные записи (профиль `demo`)

У всех демо-пользователей пароль `demo`:

| Логин | Роль | Назначение |
| :--- | :--- | :--- |
| `admin` | `admin` | Сводка из PostgreSQL, рейсы, партнёры, журнал операций, настройки ФАП-82 |
| `airline` | `airline_staff` | Управление задержками рейсов |
| `hotel` | `hotel` (`HT-01`) | Заселение пассажиров и квоты отеля |
| `driver` | `driver` (`TR-01`) | Проверка QR и посадка на трансфер |
| `storage` | `storage` (`ST-01`) | Камера хранения багажа |
| `s7dcs` | `dcs_provider` | Отправка событий регистрации DCS (также поддерживается заголовок `X-Api-Key`) |
| `terminal` | `passenger_terminal` | Киоск сканирования посадочных талонов |

---

## Автотесты и CI

Все автотесты изолированы от живой БД и фиксированных демо-данных:

```bash
# Backend (53 unit / architecture / Spring Boot теста)
cd backend && mvn test

# Emulators (7 pytest тестов API и DCS)
cd emulators && pytest -v

# Валидация docker-compose.yml
docker compose config -q
```

Подробная документация по компонентам:
- [`backend/README.md`](backend/README.md) и [`backend/ENDPOINTS.md`](backend/ENDPOINTS.md)
- [`emulators/README.md`](emulators/README.md)
- [`frontend/README.md`](frontend/README.md)
