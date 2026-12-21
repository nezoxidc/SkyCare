# SkyCare Bot Gateway & SkyCareHelper (`skycare-bot`)

Сервис доставки уведомлений и интерактивный Telegram-бот **SkyCareHelper** для пассажиров SkyCare (с поддержкой MAX и подключаемых бот-каналов).

Если `TELEGRAM_BOT_TOKEN` (или `TG_BOT_TOKEN`) не задан, сервис автоматически работает в **standby-режиме**: не совершает сетевых запросов, отвечает `200 OK` на `GET /health` (`helper_bot_active: false`), принимает уведомления на `POST /webhook/notify` и логирует их в памяти (`GET /logs`).

## 1. Настройка `TELEGRAM_BOT_TOKEN`

1. Получите токен бота у [`@BotFather`](https://t.me/BotFather) в Telegram.
2. Задайте переменные окружения в `.env` (никогда не коммитьте реальный токен в репозиторий):

```env
TELEGRAM_BOT_TOKEN=<ваш_токен_от_BotFather>
# Необязательно: код приглашения для ограничения доступа к боту
BOT_INVITE_CODE=
# Необязательно: fallback-чат для системных уведомлений
TELEGRAM_DEFAULT_CHAT_ID=
# Необязательно: интервал фоновой проверки рейсов (сек)
CHECK_SECONDS=60
```

3. Перезапустите контейнер:

```bash
docker compose up -d --build bot
```

## 2. Интерактивный бот `SkyCareHelper`

При заданном `TELEGRAM_BOT_TOKEN` сервис автоматически:
- запускает фоновый long-polling (`getUpdates`) в FastAPI `lifespan` (при наличии устаревшего webhook безопасно вызывает `deleteWebhook(drop_pending_updates=False)`);
- поддерживает команды `/start`, `/subscribe`, `/status`, `/stop`, `/help`, `/ping` и ввод `PNR ФАМИЛИЯ` (например `ABC123 IVANOV`);
- удаляет сообщение пассажира с PNR из чата и отправляет карточки с `protect_content=True`, кнопкой `📍 Отель на карте` (Яндекс Карты), `Обновить` и `Отписаться`;
- отображает время в **московском часовом поясе (МСК)**;
- сохраняет подписки в SQLite (`SKYCARE_DB`, по умолчанию `/app/data/skycare.sqlite3`) с автообновлением истёкшего `case_token` на `401` и автоматической очисткой подписки при вылетевшем рейсе / закрытом обращении (`404`/`410`);
- мгновенно обновляет карточки подписанных чатов при получении события от backend на `POST /webhook/notify` (по `case_id`, `flight_number`, `phone` или `pnr`).

## 3. Контракт `POST /webhook/notify`

Принимает `NotificationMessage` от SkyCare backend (`snake_case` или `camelCase`, `title`/`subject`, `text`/`body`):

```json
{
  "recipient": "+79991234567",
  "phone": "+79991234567",
  "flight_number": "S71042",
  "event_type": "flight_delay",
  "title": "SkyCare: задержка рейса S71042",
  "text": "Рейс S71042 задержан на 240 мин.",
  "metadata": {
    "case_id": "case-001",
    "flight_number": "S71042",
    "phone": "+79991234567"
  }
}
```

## 4. Локальные проверки

```bash
python -m py_compile skycare-bot/app/main.py skycare-bot/app/helper_bot.py skycare-bot/app/config.py
pytest skycare-bot/tests -q
```
