# SkyCare API — справочник по эндпоинтам

Версия сервиса 0.2.1-mvp. Базовый адрес локально: `http://localhost:8080`.

> **Источник истины в рантайме — Swagger.** Интерактивная документация открывается на
> `http://localhost:8080/swagger-ui.html`, описание в JSON — `/v3/api-docs` (в профиле `prod` отключено).
> Этот файл написан вручную и может отставать от кода; при расхождении верить Swagger и коду.

## Содержание

1. [Общие правила](#1-общие-правила)
2. [Все методы одной таблицей](#2-все-методы-одной-таблицей)
3. [Служебные и авторизация](#3-служебные-и-авторизация)
4. [Пассажир и терминал](#4-пассажир-и-терминал)
5. [Авиакомпания](#5-авиакомпания)
6. [Партнёры](#6-партнёры)
7. [Объекты ответов](#7-объекты-ответов)
8. [Справочники значений](#8-справочники-значений)

---

## 1. Общие правила

**Формат.** JSON, кодировка UTF-8. Имена полей в `snake_case`. Дата — `2026-10-20`, дата и время — `2026-10-20T23:10:00`
(без часового пояса). Перечисления (`status`, `service_type`, `role`, …) — в нижнем регистре, кроме кодов причин и событий
журнала (`NO_QUOTA`, `SERVICE_ISSUED`): они в верхнем. Отсутствующее значение приходит как `null`.

**Успешные ответы** всегда `200 OK`, в том числе у `POST`, которые создают объекты (`201` не используется).

**Авторизация.** Заголовок `Authorization: Bearer <токен>`. Токены двух видов:

| Токен | Откуда | Что даёт |
|---|---|---|
| Токен пользователя | `POST /api/v1/auth/login` | Доступ по роли (таблица ниже) |
| `case_token` | Поле `case_token` в ответе `POST /api/v1/scan` | Доступ пассажира **только к своему обращению**, живёт 30 минут. Повторный скан того же талона выпускает новый токен, **старый перестаёт действовать** |

Роли: `passenger_terminal`, `airline_staff`, `hotel`, `driver`, `storage`, `admin`.
`admin` проходит проверку роли везде. Демо-пользователи (профиль `demo`), пароль у всех `demo`:

| login | роль | partner_id |
|---|---|---|
| `terminal` | passenger_terminal | — |
| `airline` | airline_staff | — |
| `hotel` | hotel | HT-01 |
| `driver` | driver | TR-01 |
| `storage` | storage | ST-01 |
| `admin` | admin | — |

**Формат ошибки** (для всех ошибок бизнес-логики и валидации):

```json
{
  "error": {
    "code": "NOT_ENTITLED",
    "message": "Ожидание 3 ч 30 мин не превышает порог 8 ч (дневное время)",
    "details": { "service_type": "hotel" }
  }
}
```

`details` может быть пустым объектом. При ошибке валидации в нём перечислены поля с текстом ошибки (формулировка зависит от локали сервера): `{"barcode": "<текст>"}`.

**Коды ошибок:**

| HTTP | code | Когда |
|---|---|---|
| 400 | `BAD_REQUEST` | Нет обязательного поля, неверный формат тела или параметра, неизвестное значение перечисления |
| 401 | `UNAUTHORIZED` | Нет токена, токен недействителен, неверный логин или пароль |
| 403 | `FORBIDDEN` | Роль не подходит, чужое обращение, чужой отель |
| 404 | `CASE_NOT_FOUND`, `FLIGHT_NOT_FOUND`, `SERVICE_NOT_FOUND`, `HOTEL_NOT_FOUND` | Объект не найден |
| 409 | `NOT_ENTITLED` | Услуга не положена при текущей задержке |
| 409 | `ALREADY_ISSUED` | Такая услуга уже выдана по этому обращению |
| 409 | `ALREADY_REDEEMED` | Услуга уже оказана (или закрыта) |
| 409 | `SERVICE_CANCELLED` | Услуга снята |
| 409 | `INVALID_STATE` | Недопустимый переход, например закрыть неоказанную услугу |
| 409 | `QUOTA_BELOW_BOOKED` | Новая квота меньше уже занятого |
| 410 | `CASE_EXPIRED` | Истёк срок `case_token` — отсканируйте талон заново |
| 422 | `BCBP_INVALID` | Штрихкод не разобран |
| 422 | `INVALID_DELAY` | Фактический вылет раньше расписания |

> Известный пробел: несуществующий путь, неверный HTTP-метод и неожиданная ошибка сервера пока отвечают в стандартном
> формате Spring, а не в формате выше (см. `TODO.md`, раздел 1.4).

---

## 2. Все методы одной таблицей

| Метод | Путь | Кто может |
|---|---|---|
| GET | `/health` | все |
| GET | `/health/db` | все |
| GET | `/api/v1/rules` | все |
| POST | `/api/v1/auth/login` | все |
| GET | `/api/v1/auth/me` | любой вошедший |
| POST | `/api/v1/boarding-passes/parse` | passenger_terminal |
| POST | `/api/v1/scan` | passenger_terminal |
| GET | `/api/v1/cases/{caseId}` | `case_token` этого обращения, airline_staff |
| POST | `/api/v1/cases/{caseId}/services` | `case_token` этого обращения, airline_staff |
| POST | `/api/v1/cases/{caseId}/services/issue-all` | `case_token` этого обращения, airline_staff |
| DELETE | `/api/v1/cases/{caseId}/services/{serviceId}` | `case_token` этого обращения, airline_staff |
| GET | `/api/v1/flights` | airline_staff |
| GET | `/api/v1/flights/{flightId}` | airline_staff |
| PATCH | `/api/v1/flights/{flightId}/delay` | airline_staff |
| GET | `/api/v1/journal` | airline_staff |
| GET | `/api/v1/reports/summary` | airline_staff |
| POST | `/api/v1/verify` | по `service_type`: hotel → hotel, transfer → driver, baggage → storage |
| POST | `/api/v1/services/{serviceId}/redeem` | роль партнёра по типу услуги |
| POST | `/api/v1/services/{serviceId}/complete` | роль партнёра по типу услуги |
| GET | `/api/v1/hotels` | airline_staff, hotel |
| GET | `/api/v1/hotels/{hotelId}/quota` | hotel (свой), airline_staff |
| PUT | `/api/v1/hotels/{hotelId}/quota` | hotel (свой) |
| GET | `/api/v1/hotels/{hotelId}/bookings` | hotel (свой), airline_staff |

Во всех строках, кроме «все», добавляется `admin`. Во всех методах с ролью без токена вернётся `401`, с неподходящей ролью — `403`.

---

## 3. Служебные и авторизация

### GET /health
Открытый. Ответ: `{"status":"ok","version":"0.2.1-mvp","mode":"mvp-memory"}`.

### GET /health/db
Открытый. Ответ того же вида. Пока всегда `ok`: PostgreSQL не подключён, данные лежат в памяти процесса.

### GET /api/v1/rules
Открытый. Пороги ожидания, по которым считаются права (приложение показывает их пассажиру).

```json
{
  "version": "fap82-p99-v1",
  "hotel_day_minutes": 480,
  "hotel_night_minutes": 360,
  "baggage_minutes": 120,
  "night_start_hour": 22,
  "night_end_hour": 6
}
```

Услуга положена, если ожидание **строго больше** порога. Трансфер подчиняется тем же порогам, что и отель.
Ночь — с `night_start_hour` до `night_end_hour`, считается по **плановому** времени вылета.

### POST /api/v1/auth/login
Открытый.

```json
{ "login": "hotel", "password": "demo" }
```

Ответ:

```json
{
  "access_token": "5c0f...",
  "token_type": "bearer",
  "role": "hotel",
  "display_name": "Ресепшн «Аэро Плаза»",
  "partner_id": "HT-01"
}
```

Ошибки: `401 UNAUTHORIZED` (неверная пара), `400 BAD_REQUEST` (пустой логин или пароль).

### GET /api/v1/auth/me
Любой вошедший пользователь. Ответ: `{"id":"U-3","login":"hotel","role":"hotel","display_name":"…","partner_id":"HT-01"}`.
`case_token` здесь не подходит: это метод для пользователей.

---

## 4. Пассажир и терминал

### POST /api/v1/boarding-passes/parse
Роль: `passenger_terminal`. Разбирает штрихкод и ничего не создаёт.

```json
{ "barcode": "M1IVANOV/IVAN       EABC1234LEDSVOSU 1234 293Y012A0001 00" }
```

Ответ: [BoardingPass](#boardingpass). Ошибка: `422 BCBP_INVALID`.

В штрихкоде записан только день года (`293`), поэтому год выбирается ближайший к текущей дате.

### POST /api/v1/scan
Роль: `passenger_terminal`. Один скан — одно обращение.

```json
{ "barcode": "M1IVANOV/IVAN       EABC1234LEDSVOSU 1234 293Y012A0001 00", "kiosk_id": "T1-K03", "device_id": "dev-17" }
```

`kiosk_id` и `device_id` необязательны, пока нигде не сохраняются. Ответ: [Case](#case).

- Повторный скан того же талона на тот же рейс возвращает **то же обращение** (тот же `id`), но с **новым** `case_token` и продлённым `expires_at`.
- Рейс без задержки тоже даёт обращение, просто все права `entitled: false`.
- Ошибки: `404 FLIGHT_NOT_FOUND` (рейса с таким номером и датой нет), `422 BCBP_INVALID`, `400 BAD_REQUEST`.

### GET /api/v1/cases/{caseId}
Доступ: `case_token` этого обращения либо `airline_staff`. Ответ: [Case](#case).
Права (`entitlements`) пересчитываются при каждом чтении, потому что зависят от текущей задержки.

Ошибки: `401` (токен недействителен, в том числе старый после повторного скана), `403` (токен чужого обращения),
`404 CASE_NOT_FOUND`, `410 CASE_EXPIRED`.

### POST /api/v1/cases/{caseId}/services
Доступ: как у `GET /cases/{caseId}`. Заказать одну услугу.

```json
{ "service_type": "hotel" }
```

Ответ: [Service](#service).

- Выдано: `status: "issued"`, заполнены `provider_*` и `reference`.
- Нет свободных номеров: `status: "manual_required"`, `reason_code: "NO_QUOTA"`. Это **не ошибка**, ответ `200`.
- Ошибки: `409 NOT_ENTITLED` (в `message` объяснение, в `details.service_type` тип), `409 ALREADY_ISSUED`, `400 BAD_REQUEST`
  (нет поля или неизвестный тип; допустимо `hotel`, `transfer`, `baggage`).
- Снятая услуга не мешает: после отказа тот же тип можно заказать заново.

### POST /api/v1/cases/{caseId}/services/issue-all
Доступ: как выше. Тела нет. Выдаёт **всё положенное, что ещё не выдано**, остальное не трогает; повторный вызов безопасен.
Ответ: [Case](#case) с заполненным `services`.

### DELETE /api/v1/cases/{caseId}/services/{serviceId}
Доступ: как выше. Отказ пассажира: услуга получает `status: "cancelled"`, `reason_code: "PASSENGER_REFUSED"`,
ресурс (номер) возвращается в квоту. Ответ: [Case](#case) (снятая услуга остаётся в списке `services`).

Ошибки: `404 SERVICE_NOT_FOUND` (нет такой услуги или она из другого обращения), `409 SERVICE_CANCELLED` (уже снята),
`409 ALREADY_REDEEMED` (уже оказана, снять нельзя).

### Жизненный цикл услуги

```
            ┌──────────── redeem ────────────┐
 issued ────┤                                ▼
            │                            redeemed ── complete ──▶ completed
            └── cancel ──▶ cancelled

 manual_required ── cancel ──▶ cancelled      (redeem из manual_required запрещён: INVALID_STATE)
```

`cancel` возможен только из `issued` и `manual_required`. Оказанную услугу (`redeemed`, `completed`) снять нельзя.

---

## 5. Авиакомпания

Все методы раздела: роль `airline_staff`.

### GET /api/v1/flights
Фильтры (все необязательны): `date=2026-10-20`, `status=scheduled|delayed`, `airport=LED` (вылет или прилёт).
Ответ: массив [Flight](#flight). Неверная дата или статус: `400 BAD_REQUEST`.

### GET /api/v1/flights/{flightId}
Ответ: [Flight](#flight). Ошибка: `404 FLIGHT_NOT_FOUND`.

### PATCH /api/v1/flights/{flightId}/delay
Ввод фактического вылета.

```json
{ "actual_departure": "2026-10-20T20:00:00", "source": "manual", "comment": "борт подан раньше" }
```

`actual_departure` обязателен. `source` — `manual` (по умолчанию) или `board`. `comment` необязателен и попадает в журнал.

Ответ: [Flight](#flight). Что происходит дальше: для всех обращений рейса пересчитываются права; услуги в статусе
`issued`, которые перестали быть положенными, снимаются (`cancelled`, `reason_code: "DELAY_REDUCED"`), номера возвращаются в квоту.
Услуги `redeemed` и `completed` не трогаются. Увеличение задержки ничего автоматически не выдаёт: пассажир (или сотрудник)
запрашивает услугу сам.

Ошибки: `404 FLIGHT_NOT_FOUND`, `422 INVALID_DELAY` (раньше планового вылета), `400 BAD_REQUEST` (нет `actual_departure`).

### GET /api/v1/journal
Параметры (необязательны): `flight_id=FL-1001`, `service_type=hotel`, `limit` (по умолчанию 100).
Ответ: массив [JournalEntry](#journalentry), **новые сверху**.

### GET /api/v1/reports/summary

```json
{
  "flights_delayed": 2,
  "cases_total": 1,
  "services_issued": 3,
  "services_redeemed": 1,
  "manual_required": 0,
  "by_service_type": { "hotel": 1, "transfer": 1, "baggage": 1 }
}
```

`services_issued` включает уже оказанные; снятые и ожидающие сотрудника (`manual_required`) в него не входят.

---

## 6. Партнёры

### POST /api/v1/verify
Проверка права у стойки. **Ничего не меняет.** Роль зависит от `service_type`: `hotel` → роль `hotel`,
`transfer` → `driver`, `baggage` → `storage`.

```json
{ "barcode": "M1IVANOV/IVAN       EABC1234LEDSVOSU 1234 293Y012A0001 00", "service_type": "hotel", "checkpoint": "hotel:reception" }
```

`checkpoint` необязателен (попадает в журнал). Ответ **всегда `200`**, решение в теле:

```json
{
  "decision": "allow",
  "reason_code": "OK",
  "message": "Бронь подтверждена: Аэро Плаза, BRN-0001",
  "service": { "...": "Service" },
  "passenger": { "surname": "IVANOV", "given_name": "IVAN", "pnr": "ABC1234", "seat": "12A" },
  "flight": { "...": "Flight" }
}
```

| decision | reason_code | Когда |
|---|---|---|
| `allow` | `OK` | Услуга выдана и не оказана |
| `allow` | `READY_FOR_PICKUP` | Только багаж: уже принят, можно выдавать |
| `deny` | `CASE_NOT_FOUND` | Пассажир не сканировал талон на терминале (или рейс неизвестен); `service`, `passenger`, `flight` = `null` |
| `deny` | `NOT_ENTITLED` | Услуга не положена, в `message` объяснение |
| `deny` | `MANUAL_REQUIRED` | Положена, но не оформлена, либо ждёт сотрудника |
| `deny` | `ALREADY_REDEEMED` | Уже оказана (кроме багажа) |
| `deny` | `ALREADY_COMPLETED` | Уже закрыта |
| `deny` | `SERVICE_CANCELLED` | Снята (отказ или сокращение задержки) |

Ошибки: `403` (роль не соответствует `service_type`), `422 BCBP_INVALID`, `400 BAD_REQUEST`.

### POST /api/v1/services/{serviceId}/redeem
Зафиксировать оказание: заселение, посадка, приём багажа. Роль партнёра по типу этой услуги. Тело необязательно:

```json
{ "checkpoint": "hotel:reception" }
```

Поля `actor` и `note` принимаются, но пока игнорируются: в журнал актором пишется логин из токена.
Ответ: [Service](#service) со статусом `redeemed`.

Ошибки: `404 SERVICE_NOT_FOUND`, `409 ALREADY_REDEEMED`, `409 SERVICE_CANCELLED`, `409 INVALID_STATE` (из `manual_required`), `403`.

### POST /api/v1/services/{serviceId}/complete
Закрыть услугу: выезд, высадка, выдача багажа. Тела нет. Только после `redeem`. Ответ: [Service](#service) со статусом `completed`.

Ошибки: `404`, `409 INVALID_STATE` (ещё не оказана), `409 ALREADY_REDEEMED` (уже закрыта), `409 SERVICE_CANCELLED`, `403`.

### Отель

Роль `hotel` видит и меняет **только свой** отель (`partner_id` из токена должен совпасть с `hotelId`), иначе `403 FORBIDDEN`.

#### GET /api/v1/hotels
Роли: `airline_staff`, `hotel`. Ответ: массив [Hotel](#hotel).

#### GET /api/v1/hotels/{hotelId}/quota?date=2026-10-20
Роли: `hotel` (свой), `airline_staff`. Параметр `date` **обязателен** (`400`, если нет или неверного формата).
Ответ: [Quota](#quota). Если квота на дату не задана — `total: 0, booked: 0, available: 0`. Ошибка: `404 HOTEL_NOT_FOUND`.

#### PUT /api/v1/hotels/{hotelId}/quota
Роль: `hotel` (свой). Установить общую квоту на дату.

```json
{ "date": "2026-10-20", "total": 8 }
```

`total >= 0`. Ответ: [Quota](#quota). Ошибки: `409 QUOTA_BELOW_BOOKED` (меньше уже занятого), `404`, `403`, `400`.
Номера списываются по **дате рейса**.

#### GET /api/v1/hotels/{hotelId}/bookings?status=issued
Роли: `hotel` (свой), `airline_staff`. `status` необязателен (`issued`, `redeemed`, `completed`, `cancelled`, `manual_required`).
Ответ: массив [Booking](#booking).

---

## 7. Объекты ответов

### BoardingPass
`surname`, `given_name`, `pnr`, `origin`, `destination`, `carrier`, `flight_number` (`SU1234`), `flight_date`, `seat` (`12A`,
без ведущих нулей), `compartment` (`Y`), `sequence_number` (`1`).

### Case
```json
{
  "id": "CASE-0001",
  "case_token": "case.tok-3f1c...",
  "status": "active",
  "passenger": { "surname": "IVANOV", "given_name": "IVAN", "pnr": "ABC1234", "seat": "12A" },
  "flight": { "...": "Flight" },
  "wait_minutes": 520,
  "day_part": "day",
  "rules_version": "fap82-p99-v1",
  "entitlements": [
    {
      "service_type": "hotel",
      "entitled": true,
      "wait_minutes": 520,
      "threshold_minutes": 480,
      "day_part": "day",
      "reason_code": "FAP82_P99_HOTEL",
      "explanation": "Ожидание 8 ч 40 мин превышает порог 8 ч (дневное время)"
    }
  ],
  "services": [ { "...": "Service" } ],
  "created_at": "2026-10-20T15:02:11",
  "expires_at": "2026-10-20T15:32:11"
}
```

`entitlements` всегда содержит три элемента: `hotel`, `transfer`, `baggage`. У не положенной услуги `entitled: false`,
`reason_code: "NOT_ENTITLED"`, а в `explanation` написано, почему («Ожидание 3 ч 30 мин не превышает порог 8 ч (дневное время)»).

### Service
```json
{
  "id": "SRV-0001",
  "case_id": "CASE-0001",
  "service_type": "hotel",
  "status": "issued",
  "provider_id": "HT-01",
  "provider_name": "Аэро Плаза",
  "provider_address": "Шоссейная ул., 2",
  "reference": "BRN-0001",
  "scheduled_at": null,
  "issued_at": "2026-10-20T15:02:12",
  "redeemed_at": null,
  "completed_at": null,
  "reason_code": "FAP82_P99_HOTEL",
  "note": "Заезд по посадочному талону, повторная проверка не нужна"
}
```

`reference`: `BRN-…` (бронь), `TRN-…` (трансфер), `LCK-…` (хранение багажа). `scheduled_at` пока всегда `null`.
`reason_code`: основание права при выдаче; `NO_QUOTA` у `manual_required`; `DELAY_REDUCED` или `PASSENGER_REFUSED` у снятой.
У `manual_required` поля `provider_*`, `reference`, `issued_at` равны `null`.

### Flight
```json
{
  "id": "FL-1001",
  "carrier": "SU",
  "flight_number": "SU1234",
  "flight_date": "2026-10-20",
  "origin": "LED",
  "destination": "SVO",
  "scheduled_departure": "2026-10-20T14:30:00",
  "actual_departure": "2026-10-20T23:10:00",
  "delay_minutes": 520,
  "status": "delayed",
  "delay_source": "manual",
  "cases_count": 1
}
```

Без введённой задержки: `actual_departure: null`, `delay_minutes: 0`, `status: "scheduled"`, `delay_source: null`.

### JournalEntry
`id` (`LOG-0001`), `timestamp`, `event`, `case_id`, `service_id`, `service_type`, `flight_number`, `actor`, `details`.
Поля, не относящиеся к событию, равны `null`. `actor`: логин пользователя, `passenger` (действие по `case_token`) или `system`.

### Hotel
`id`, `name`, `address`, `distance_km`, `phone`.

### Quota
`hotel_id`, `date`, `total`, `booked`, `available` (= `total − booked`).

### Booking
`service_id`, `reference`, `status`, `surname`, `flight_number`, `issued_at`.

---

## 8. Справочники значений

| Поле | Значения |
|---|---|
| `service_type` | `hotel`, `transfer`, `baggage` |
| Service `status` | `issued`, `redeemed`, `completed`, `cancelled`, `manual_required` |
| Flight `status` | `scheduled`, `delayed` |
| `delay_source` | `manual`, `board` |
| `day_part` | `day`, `night` |
| Case `status` | `active` |
| `role` | `passenger_terminal`, `airline_staff`, `hotel`, `driver`, `storage`, `admin` |
| `decision` | `allow`, `deny` |
| Entitlement `reason_code` | `FAP82_P99_HOTEL`, `FAP82_P99_TRANSFER`, `FAP82_BAGGAGE`, `NOT_ENTITLED` |
| Service `reason_code` | основание права (выше), `NO_QUOTA`, `DELAY_REDUCED`, `PASSENGER_REFUSED` |
| Verify `reason_code` | `OK`, `READY_FOR_PICKUP`, `NOT_ENTITLED`, `MANUAL_REQUIRED`, `ALREADY_REDEEMED`, `ALREADY_COMPLETED`, `SERVICE_CANCELLED`, `CASE_NOT_FOUND` |
| Journal `event` | `CASE_CREATED`, `SERVICE_ISSUED`, `SERVICE_MANUAL_REQUIRED`, `SERVICE_REDEEMED`, `SERVICE_COMPLETED`, `SERVICE_CANCELLED`, `VERIFY_ALLOW`, `VERIFY_DENY`, `FLIGHT_DELAY_UPDATED`, `QUOTA_UPDATED` |

## Демо-данные (профиль demo)

| Рейс | Номер | Маршрут | План → факт | Ожидание |
|---|---|---|---|---|
| `FL-1001` | SU1234 | LED → SVO | 14:30 → 23:10 (20.10) | 520 мин, день: положены отель, трансфер, багаж |
| `FL-1002` | SU1500 | SVO → LED | 09:00, без задержки | 0 мин: ничего не положено |
| `FL-1003` | SU2100 | LED → KGD | 22:30 → 05:00 (21.10) | 390 мин, ночь: порог отеля 360, положены все три |

Отель `HT-01` «Аэро Плаза», квота на 2026-10-20 — 5 номеров. Все рейсы на 20.10.2026 (день года 293: `…293Y…` в штрихкоде).
