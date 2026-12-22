# SkyCare вЂ” РїР»Р°С‚С„РѕСЂРјР° РїРѕРјРѕС‰Рё РїР°СЃСЃР°Р¶РёСЂР°Рј РїСЂРё Р·Р°РґРµСЂР¶РєРµ СЂРµР№СЃР°

**SkyCare** Р°РІС‚РѕРјР°С‚РёР·РёСЂСѓРµС‚ СЂР°СЃС‡С‘С‚ Рё РІС‹РґР°С‡Сѓ РїРѕР»РѕР¶РµРЅРЅС‹С… РїРѕ Р¤РђРџ-82 Рї. 99 СѓСЃР»СѓРі (РіРѕСЃС‚РёРЅРёС†Р°, С‚СЂР°РЅСЃС„РµСЂ, РєР°РјРµСЂР° С…СЂР°РЅРµРЅРёСЏ Р±Р°РіР°Р¶Р°) РїСЂРё Р·Р°РґРµСЂР¶РєРµ Р°РІРёР°СЂРµР№СЃРѕРІ, РїСЂРёРЅРёРјР°РµС‚ РїРѕС‚РѕРє СЂРµРіРёСЃС‚СЂР°С†РёР№ Рё СЂР°СЃРїРёСЃР°РЅРёРµ РѕС‚ РїРѕСЃС‚Р°РІС‰РёРєР° DCS (`S7 DCS`) РІ Р±Р°Р·Сѓ PostgreSQL 16 (9 С‚Р°Р±Р»РёС†), СЂР°СЃСЃС‹Р»Р°РµС‚ РјРіРЅРѕРІРµРЅРЅС‹Рµ СѓРІРµРґРѕРјР»РµРЅРёСЏ РїР°СЃСЃР°Р¶РёСЂР°Рј С‡РµСЂРµР· Telegram-Р±РѕС‚Р° (`SkyCareHelper`) Рё РїСЂРµРґРѕСЃС‚Р°РІР»СЏРµС‚ РІРµР±-РєР°Р±РёРЅРµС‚С‹ РґР»СЏ РїР°СЃСЃР°Р¶РёСЂРѕРІ, СЃРѕС‚СЂСѓРґРЅРёРєРѕРІ Р°РІРёР°РєРѕРјРїР°РЅРёРё Рё Р°РґРјРёРЅРёСЃС‚СЂР°С‚РѕСЂРѕРІ.

---

## РЎС‚СЂСѓРєС‚СѓСЂР° СЂРµРїРѕР·РёС‚РѕСЂРёСЏ

```text
SkyCare/
в”њв”Ђв”Ђ backend/              # Java 21 / Spring Boot 3 REST API + PostgreSQL 16 (data.*, dictionaries.*)
в”њв”Ђв”Ђ frontend/             # Р’РµР±-РїР»Р°С‚С„РѕСЂРјР° (SPA + Nginx 1.27, auth_request gate РґР»СЏ СЌРјСѓР»СЏС‚РѕСЂРѕРІ)
в”њв”Ђв”Ђ emulators/            # FastAPI-СЌРјСѓР»СЏС‚РѕСЂС‹ (DCS СЃРѕ СЃРєРѕР»СЊР·СЏС‰РёРј РїСѓР»РѕРј 42 500 РїР°СЃСЃ., PMS, С‚СЂР°РЅСЃС„РµСЂС‹, Р±Р°РіР°Р¶, SMS, С€С‚СЂРёС…РєРѕРґС‹)
в”њв”Ђв”Ђ bot/                  # FastAPI-С€Р»СЋР· СѓРІРµРґРѕРјР»РµРЅРёР№ + РёРЅС‚РµСЂР°РєС‚РёРІРЅС‹Р№ Telegram-Р±РѕС‚ SkyCareHelper (Рё Р°РґР°РїС‚РµСЂ MAX)
в”њв”Ђв”Ђ docker/postgres/      # РРґРµРјРїРѕС‚РµРЅС‚РЅР°СЏ РёРЅРёС†РёР°Р»РёР·Р°С†РёСЏ 9 С‚Р°Р±Р»РёС† PostgreSQL (init.sql)
в”њв”Ђв”Ђ docs/                 # OpenAPI 3.0.3 (skycare.yaml, emulators.yaml), СЃС…РµРјР° Р‘Р” (schema.sql, schema.dbml), C4/C2
в”њв”Ђв”Ђ docker-compose.yml    # Р•РґРёРЅС‹Р№ СЃС‚РµРє РёР· 5 СЃРµСЂРІРёСЃРѕРІ: postgres + backend + emulators + bot + frontend
в”њв”Ђв”Ђ .env.example          # РЁР°Р±Р»РѕРЅ РїРµСЂРµРјРµРЅРЅС‹С… РѕРєСЂСѓР¶РµРЅРёСЏ (СЃРµРєСЂРµС‚С‹ РЅРµ С…СЂР°РЅСЏС‚СЃСЏ РІ git)
в””в”Ђв”Ђ .github/workflows/    # CI (Docker Compose, Maven tests, pytest) Рё РґРµРїР»РѕР№
```

---

## РђСЂС…РёС‚РµРєС‚СѓСЂР° Рё СЃС‚РµРє

| РљРѕРјРїРѕРЅРµРЅС‚ | РўРµС…РЅРѕР»РѕРіРёРё | РџРѕСЂС‚ | РќР°Р·РЅР°С‡РµРЅРёРµ |
| :--- | :--- | :---: | :--- |
| **PostgreSQL** ([`docker/postgres/`](docker/postgres/init.sql)) | PostgreSQL 16 Alpine (`TZ=Europe/Moscow`) | `5433` в†’ `5432` | 9 С‚Р°Р±Р»РёС† РІ 2 СЃС…РµРјР°С…: `dictionaries` (`airlines`, `airports`, `users`, `hotels`) Рё `data` (`flights`, `delays`, `passes`, `baggage`, `transfers`) |
| **Backend** ([`backend/`](backend/README.md)) | Java 21, Spring Boot 3.3, Spring JDBC, Springdoc OpenAPI | `8080` | РџСЂР°РІР° Р¤РђРџ-82, СЃРєР°РЅ BCBP / РІС…РѕРґ `PNR + С„Р°РјРёР»РёСЏ`, 90-РґРЅРµРІРЅС‹Р№ РєР°Р»РµРЅРґР°СЂСЊ СЂРµР№СЃРѕРІ СЃ РїР°РіРёРЅР°С†РёРµР№, Р°РІС‚РѕРѕС‡РёСЃС‚РєР° РІС‹Р»РµС‚РµРІС€РёС… СЂРµР№СЃРѕРІ (РњРЎРљ), pluggable SPI СѓРІРµРґРѕРјР»РµРЅРёР№, РїСЂРѕРєСЃРё С€С‚СЂРёС…РєРѕРґРѕРІ |
| **Emulators** ([`emulators/`](emulators/README.md)) | Python 3.12, FastAPI, Uvicorn, httpx, Pillow/PDF417/QR/Aztec | `127.0.0.1:8081` *(Р·Р°РєСЂС‹С‚ СЃРЅР°СЂСѓР¶Рё; РґРѕСЃС‚СѓРї С‡РµСЂРµР· `/emulators-gate/` РёР· `/admin`)* | РЎРєРѕР»СЊР·СЏС‰РёР№ РїСѓР» `42 500` РїР°СЃСЃР°Р¶РёСЂРѕРІ РЅР° 90 РґРЅРµР№ СЂР°СЃРїРёСЃР°РЅРёСЏ, СЌРјСѓР»СЏС‚РѕСЂС‹ РѕС‚РµР»РµР№ (PMS), С‚СЂР°РЅСЃС„РµСЂРѕРІ, РєР°РјРµСЂС‹ С…СЂР°РЅРµРЅРёСЏ, SMS-С€Р»СЋР· Рё РіРµРЅРµСЂР°С‚РѕСЂ С€С‚СЂРёС…РєРѕРґРѕРІ |
| **Bot Gateway** ([`bot/`](bot/README.md)) | Python 3.12, FastAPI, SQLite (`skycare_bot_data`) | РІРЅСѓС‚СЂРµРЅРЅРёР№ `8090` | РРЅС‚РµСЂР°РєС‚РёРІРЅС‹Р№ Telegram-Р±РѕС‚ `SkyCareHelper` (РїРѕРґРїРёСЃРєР° РїРѕ `PNR + С„Р°РјРёР»РёСЏ`, РјРіРЅРѕРІРµРЅРЅС‹Рµ push С‡РµСЂРµР· `POST /webhook/notify`) Рё Р°РґР°РїС‚РµСЂ MAX |
| **Frontend** ([`frontend/`](frontend/README.md)) | HTML5/CSS3/ES6+ SPA, Nginx 1.27 | `${FRONTEND_PORT:-8082}` в†’ `80` | РљР°Р±РёРЅРµС‚ РїР°СЃСЃР°Р¶РёСЂР° (`/passenger`), РєР°Р±РёРЅРµС‚ Р°РІРёР°РєРѕРјРїР°РЅРёРё (`/airline`), Р°РґРјРёРЅ-РїР°РЅРµР»СЊ (`/admin`, `/admin/flights`, `/admin/passes`, `/admin/barcodes`) |

---

## Р‘С‹СЃС‚СЂС‹Р№ Р·Р°РїСѓСЃРє (Docker Compose)

1. РЎРєРѕРїРёСЂСѓР№С‚Рµ С€Р°Р±Р»РѕРЅ РїРµСЂРµРјРµРЅРЅС‹С… РѕРєСЂСѓР¶РµРЅРёСЏ Рё Р·Р°РґР°Р№С‚Рµ СЃРІРѕРё Р·РЅР°С‡РµРЅРёСЏ:

```bash
cp .env.example .env
# Р—Р°РґР°Р№С‚Рµ DB_PASSWORD, SKYCARE_DCS_API_KEY, SWAGGER_PASSWORD, TELEGRAM_BOT_TOKEN (РѕРїС†РёРѕРЅР°Р»СЊРЅРѕ)
```

2. РџРѕРґРЅРёРјРёС‚Рµ СЃС‚РµРє РёР· 5 СЃРµСЂРІРёСЃРѕРІ:

```bash
docker compose up -d --build
```

3. РџРѕСЃР»Рµ Р·Р°РїСѓСЃРєР° РґРѕСЃС‚СѓРїРЅС‹:

- **Р’РµР±-РїР»Р°С‚С„РѕСЂРјР° SkyCare:** `http://localhost:8082/`
- **РљР°Р±РёРЅРµС‚ РїР°СЃСЃР°Р¶РёСЂР°:** `http://localhost:8082/passenger`
- **Р’С…РѕРґ СЃРѕС‚СЂСѓРґРЅРёРєРѕРІ (`admin` / `airline`):** `http://localhost:8082/login`
- **Р­РјСѓР»СЏС‚РѕСЂС‹ (С‚РѕР»СЊРєРѕ РёР· `/admin` РїРѕ РєРЅРѕРїРєРµ В«РћС‚РєСЂС‹С‚СЊ СЌРјСѓР»СЏС‚РѕСЂС‹В»):** `http://localhost:8082/emulators-gate/`
- **Backend Swagger UI (HTTP Basic Auth):** `http://localhost:8080/swagger-ui.html`
- **РџСЂРѕРІРµСЂРєР° Р·РґРѕСЂРѕРІСЊСЏ Р‘Р”:** `http://localhost:8080/health/db`
- **OpenAPI Рё РґРёР°РіСЂР°РјРјС‹:** [`docs/skycare.yaml`](docs/skycare.yaml), [`docs/emulators.yaml`](docs/emulators.yaml), [`docs/db/schema.sql`](docs/db/schema.sql), [`docs/db/schema.dbml`](docs/db/schema.dbml), [`docs/architecture/SkyCare_C4_context.drawio`](docs/architecture/SkyCare_C4_context.drawio), [`docs/architecture/SkyCare_C2_container.drawio`](docs/architecture/SkyCare_C2_container.drawio)

---

## РЈС‡С‘С‚РЅС‹Рµ Р·Р°РїРёСЃРё РїРѕ СѓРјРѕР»С‡Р°РЅРёСЋ (РїСЂРѕС„РёР»СЊ `demo`)

РџР°СЂРѕР»Рё `admin` Рё `airline` РїРµСЂРµРѕРїСЂРµРґРµР»СЏСЋС‚СЃСЏ С‡РµСЂРµР· `.env` (`SKYCARE_ADMIN_PASSWORD`, `SKYCARE_AIRLINE_PASSWORD`):

| Р›РѕРіРёРЅ | РџР°СЂРѕР»СЊ РїРѕ СѓРјРѕР»С‡Р°РЅРёСЋ | Р РѕР»СЊ | РќР°Р·РЅР°С‡РµРЅРёРµ |
| :--- | :--- | :--- | :--- |
| `admin` | `skycare_admin` | `admin` | РћР±Р·РѕСЂ, 90-РґРЅРµРІРЅС‹Р№ РєР°Р»РµРЅРґР°СЂСЊ СЂРµР№СЃРѕРІ (read-only), РЅРµРѕРіСЂР°РЅРёС‡РµРЅРЅС‹Р№ РїРѕРёСЃРє РїРѕСЃР°РґРѕС‡РЅС‹С…, РіРµРЅРµСЂР°С‚РѕСЂ С€С‚СЂРёС…РєРѕРґРѕРІ, РґРѕСЃС‚СѓРї РІ `/emulators-gate/` |
| `airline` | `skycare_airline` | `airline_staff` | 90-РґРЅРµРІРЅС‹Р№ РєР°Р»РµРЅРґР°СЂСЊ СЂРµР№СЃРѕРІ, РІРІРѕРґ/РёР·РјРµРЅРµРЅРёРµ Р·Р°РґРµСЂР¶РµРє (`PATCH /api/v1/flights/{id}/delay`), СЃРїРёСЃРѕРє РїР°СЃСЃР°Р¶РёСЂРѕРІ СЂРµР№СЃР° |
| `s7dcs` | `demo` | `dcs_provider` | РџРѕСЃС‚Р°РІС‰РёРє DCS: Р·Р°РіСЂСѓР·РєР° СЂР°СЃРїРёСЃР°РЅРёСЏ (`POST /api/v1/flights`, `/import`) Рё РїРѕСЃР°РґРѕС‡РЅС‹С… (С‚Р°РєР¶Рµ РїРѕ `X-Api-Key`) |
| `terminal` | `demo` | `passenger_terminal` | РђРІС‚РѕСЂРёР·Р°С†РёСЏ РІРµР±-РєР°Р±РёРЅРµС‚Р° РїР°СЃСЃР°Р¶РёСЂР°, РјРѕР±РёР»СЊРЅРѕРіРѕ СЃРєР°РЅРµСЂР° Рё Telegram-Р±РѕС‚Р° |

---

## РђРІС‚РѕС‚РµСЃС‚С‹ Рё CI

```bash
# Backend (81 unit / architecture / Spring Boot С‚РµСЃС‚)
cd backend && mvn test

# Emulators (20 pytest С‚РµСЃС‚РѕРІ: РїР°СЂС‚РЅС‘СЂС‹, DCS, СЃРєРѕР»СЊР·СЏС‰РёР№ РїСѓР» 42.5k, С€С‚СЂРёС…РєРѕРґС‹)
cd emulators && pytest -q

# Bot Gateway (9 pytest С‚РµСЃС‚РѕРІ: standby, webhook push, SQLite, 401/404 РѕР±СЂР°Р±РѕС‚РєР°)
cd bot && pytest -q

# Р’Р°Р»РёРґР°С†РёСЏ docker-compose.yml
docker compose config -q
```

Р”РѕРєСѓРјРµРЅС‚Р°С†РёСЏ РїРѕ РјРѕРґСѓР»СЏРј:
- [`backend/README.md`](backend/README.md) Рё [`backend/ENDPOINTS.md`](backend/ENDPOINTS.md)
- [`emulators/README.md`](emulators/README.md)
- [`bot/README.md`](bot/README.md)
- [`frontend/README.md`](frontend/README.md)
