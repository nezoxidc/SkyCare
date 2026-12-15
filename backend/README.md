# SkyCare API — бэкенд MVP

Spring Boot 3 / Java 21 / Maven / PostgreSQL 16 (Flyway). Реализует `API.md` (контракт MVP v1) и модуль приёма данных от поставщика DCS (`S7 DCS` / `Astra DCS`).

Справочник по методам — [ENDPOINTS.md](ENDPOINTS.md), интерактивная документация — Swagger UI (см. ниже), спецификация DCS Ingest API в OpenAPI 3.0.3 YAML — [../docs/skycare-dcs-ingest-openapi.yaml](../docs/skycare-dcs-ingest-openapi.yaml). Что дорабатывать дальше — [TODO.md](TODO.md).

> **Статус.** Версия `0.3.0-mvp`: подключена **PostgreSQL 16** (Docker Compose + Flyway миграция `V1__init_dcs_ingest.sql`), реализован REST API приёма рейсов и регистраций пассажиров (`/api/v1/integrations/dcs/*`) с валидацией, защитой от дублей (`409 DUPLICATE_CHECK_IN`), проверкой `X-Api-Key` / Bearer `DCS_PROVIDER` и связкой с `/api/v1/scan`. 53 изолированных автотеста (без привязки к живой БД и фиксированным демо-данным) проходят успешно.

## Запуск

Нужны **JDK 21**, **Maven 3.9+** и **Docker Desktop** (для PostgreSQL).

```bash
# 1. Поднять PostgreSQL 16 (порт 5433, база skycare, логин/пароль skycare)
docker compose up -d

# 2. Запустить бэкенд (Flyway автоматически применит миграцию V1__init_dcs_ingest.sql)
mvn spring-boot:run        # http://localhost:8080, профиль demo

# 3. Запустить автотесты (работают автономно на мок-данных без БД)
mvn test
```

Профиль `demo` включён по умолчанию (`spring.profiles.active=demo` в `application.properties`).
В проде задайте `SPRING_PROFILES_ACTIVE=prod`: демо-данные и демо-пользователи тогда не создаются.

Демо-пользователи (пароль у всех `demo`):

| login | роль | назначение |
|---|---|---|
| `airline` | `airline_staff` | Сотрудник авиакомпании (единственная роль для загрузки рейсов и ввода задержек) |
| `admin` | `admin` | Администратор SkyCare (мониторинг БД, журнал, настройки) |
| `terminal` | `passenger_terminal` | Служебный токен киоска сканирования посадочных |
| `s7dcs` | `dcs_provider` | Служебный токен поставщика DCS (также поддерживается `X-Api-Key`) |

Для интеграции поставщика DCS также поддерживается API-ключ: заголовок `X-Api-Key: skycare-dcs-demo-key` (задаётся в `skycare.dcs.api-key`).

## Приём данных от поставщика DCS (S7 / Astra)

- `POST /api/v1/integrations/dcs/flights` — загрузка одного рейса (upsert)
- `POST /api/v1/integrations/dcs/flights/batch` — пакетная загрузка расписания (до 500 рейсов за запрос)
- `POST /api/v1/integrations/dcs/check-ins` — приём факта регистрации пассажира (валидация полей, сохранение в `passengers` + `dcs_flights` + `check_ins`, защита от дублей `409 Conflict / DUPLICATE_CHECK_IN`)
- `POST /api/v1/integrations/dcs/check-ins/batch` — пакетный приём регистраций со сводкой (`accepted`, `duplicates`, `invalid`)
- `GET /api/v1/integrations/dcs/check-ins?limit=50` — последние сохранённые регистрации из PostgreSQL
- `GET /api/v1/integrations/dcs/stats` — счётчики записей в БД (`passengers_count`, `flights_count`, `check_ins_count`, `duplicates_rejected`)
- `GET /health/db` — реальная проверка соединения с PostgreSQL (`SELECT 1`)

### Одноразовая загрузка тестового SQL-дампа (опционально)

```bash
docker exec -i skycare-postgres psql -U skycare -d skycare < ../skycare-emulators/generated/seed_postgres.sql
```

Демо-данные: рейсы `FL-1001` SU1234 (LED→SVO, задержка 520 мин), `FL-1002` SU1500 (без задержки),
`FL-1003` SU2100 (ночной, задержка 390 мин) на 2026-10-20; отель `HT-01` «Аэро Плаза», квота 5 номеров.

## Документация API

- **Swagger UI:** http://localhost:8080/swagger-ui.html — можно вызывать методы прямо из браузера. Кнопка **Authorize** принимает токен из `POST /auth/login` или `case_token` из ответа скана.
- **OpenAPI JSON:** http://localhost:8080/v3/api-docs — для генерации клиентов и контрактных тестов.
- **[ENDPOINTS.md](ENDPOINTS.md)** — те же методы текстом: роли, тела запросов и ответов, коды ошибок, жизненный цикл услуги.

В профиле `prod` Swagger отключён (`application-prod.properties`).

## Проверка руками

```bash
B=http://localhost:8080/api/v1
TOKEN=$(curl -s -X POST $B/auth/login -H 'Content-Type: application/json' \
  -d '{"login":"terminal","password":"demo"}' | python3 -c 'import sys,json;print(json.load(sys.stdin)["access_token"])')

# один скан → права
curl -s -X POST $B/scan -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"barcode":"M1IVANOV/IVAN       EABC1234LEDSVOSU 1234 293Y012A0001 00","kiosk_id":"T1-K03","device_id":"dev"}'

# выдать всё положенное (case_token из ответа скана подойдёт вместо $TOKEN)
curl -s -X POST $B/cases/CASE-0001/services/issue-all -H "Authorization: Bearer $TOKEN"
```

## Структура кода

Пакеты по функциональности; внутри каждого модуля слои `web → application → domain`, `infra → domain`.

| Модуль | Отвечает за |
|---|---|
| `auth` | вход, роли, проверка доступа |
| `boardingpass` | разбор штрихкода IATA BCBP |
| `dcs` | порт интеграции с DCS (Astra DCS / Leonardo): проверка регистрации пассажира и манифест рейса (`InMemoryDcsClient` в демо) |
| `entitlement` | права по ФАП-82: пороги (`Rules`) и политики на каждый вид услуги |
| `flight` | рейсы, ввод задержки (публикует событие) |
| `caseflow` | обращение и услуги: скан, заказ, отказ, проверка, оказание, пересчёт при смене задержки |
| `partner.hotel` | квоты и брони отеля, выдача номера |
| `partner.transfer`, `partner.baggage` | заглушки (выдают услугу без места/ячейки) |
| `journal` | журнал: слушает события, пишет записи |
| `report` | сводка |
| `common`, `config`, `system` | ошибки, события, счётчики; настройки и демо-данные; `/health` |

Ключевые решения:
- **Партнёры подключаются через порт** `ServiceProvisioner`: новый вид партнёра = новая реализация, обращения не меняются.
- **Журнал и пересчёт прав работают через события** (`FlightDelayUpdated`, `ServiceIssued` и др.), бизнес-код журнал не вызывает.
- **Жизненный цикл услуги защищён в сущности** `ServiceOrder` (`redeem` / `complete` / `cancel`).
- **Хранилища за интерфейсами** (`*Repository`), сейчас реализации в памяти; PostgreSQL заменит только `infra`.
- **Пороги ФАП-82 и срок токена — в `application.properties`** (`skycare.rules.*`, `skycare.cases.*`).

`ArchitectureTest` не даёт нарушить слои и завести циклы между модулями.

## Что реализовано

Служебные методы, авторизация, `parse`, `scan` (идемпотентный), обращения и услуги
(`issue-all`, заказ, отказ), рейсы и ручной ввод задержки с пересчётом прав, журнал, сводка,
`verify` / `redeem` / `complete`, отели (список, квота GET/PUT, брони).
Роли и `case_token` (30 минут) проверяются, ошибки отдаются в формате контракта.

## Чего пока нет

PostgreSQL; трансферы (`/transfers/*`) и камера хранения (`/baggage/lockers`) как полноценные модули;
ручной режим `POST /manual/cases`; JWT и Spring Security; проверка принадлежности услуги партнёру
для водителей и камеры хранения. Полный список с приоритетами — в `TODO.md`.

## Допущения и отклонения от контракта

- **Образец штрихкода в контракте — 57 символов**, а стандарт требует 60 (имя 20 символов, в образце 18).
  Строки короче 60 разбираются запасным регулярным выражением, ≥ 60 — строго по позициям. Образец в `API.md` стоит поправить.
- В штрихкоде только день года; год выбирается так, чтобы дата была ближе всего к сегодняшней.
- `day_part` определяется по **плановому** времени вылета (ночь: 22:00–06:00, настраивается).
- Багаж положен при ожидании больше `baggage_minutes`; трансфер подчиняется тем же порогам, что и отель.
- Коды ошибок, которых нет в контракте: `INVALID_STATE` (409), `HOTEL_NOT_FOUND` (404); `BAD_REQUEST` всегда 400.
- Статус рейса `departed` не выставляется (нет метода, который его меняет).
