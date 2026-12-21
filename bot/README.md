# SkyCare Bot Gateway (`skycare-bot`)

Лёгкий FastAPI-сервис доставки уведомлений SkyCare пассажирам через **Telegram**, **MAX** и любые другие подключаемые бот-каналы.

Если токены не заданы, сервис автоматически работает в **standby-режиме**: принимает запросы от SkyCare backend на `POST /webhook/notify`, логирует их в памяти (`GET /logs`) и не мешает работе основного приложения.

## 1. Получение `TELEGRAM_BOT_TOKEN` у `@BotFather`

1. Откройте Telegram и найдите официального бота [`@BotFather`](https://t.me/BotFather).
2. Отправьте команду `/newbot`, задайте имя (например, `SkyCare Уведомления`) и username (должен оканчиваться на `bot`).
3. Скопируйте выданный токен вида `123456789:AAH...`.
4. (Опционально) Для тестового чата узнайте `chat_id` (например, через `@userinfobot` или `getUpdates`) и укажите его в `TELEGRAM_DEFAULT_CHAT_ID`.

Добавьте переменные в `.env` рядом с `docker-compose.yml`:

```env
TELEGRAM_BOT_TOKEN=123456789:AAH...
TELEGRAM_DEFAULT_CHAT_ID=123456789
# Необязательно: сохранение подписчиков на диск
SUBSCRIBERS_FILE=/app/data/subscribers.json
```

Перезапустите контейнер:

```bash
docker compose up -d --build bot
```

## 2. Подключение webhook или long-polling

### Вариант A: Webhook (рекомендуется для продакшена)

Опубликуйте маршрут к `POST /webhook/telegram` по HTTPS и зарегистрируйте webhook в Telegram:

```bash
curl -X POST "https://api.telegram.org/bot${TELEGRAM_BOT_TOKEN}/setWebhook" \
  -H "Content-Type: application/json" \
  -d '{"url": "https://your-domain.example/bot-webhook/telegram"}'
```

Когда пассажир отправит боту команду:
- `/start C5LC6S` — бот привяжет `chat_id` к коду брони (PNR);
- `/start +79991234567` — бот привяжет `chat_id` к номеру телефона.

### Вариант B: Long-polling (удобно локально без HTTPS)

Можно запустить отдельный скрипт, который вызывает `GET https://api.telegram.org/bot<TOKEN>/getUpdates` и пересылает каждый `update` локально на `http://127.0.0.1:8090/webhook/telegram`.

## 3. Связь со SkyCare backend (`NotificationDispatcher`)

В `skycare-backend` плагин `NotificationDispatcher` отправляет события на URL:

```env
SKYCARE_NOTIFICATION_CHANNELS=sms,telegram,max,webhook
SKYCARE_TELEGRAM_WEBHOOK_URL=http://bot:8090/webhook/notify
SKYCARE_MAX_WEBHOOK_URL=http://bot:8090/webhook/notify
```

Контракт `POST /webhook/notify` принимает JSON `NotificationMessage` (в `snake_case` или `camelCase`):

```json
{
  "recipient": "+79991234567",
  "phone": "+79991234567",
  "flight_number": "S71042",
  "flight_date": "2026-12-22",
  "event_type": "FLIGHT_DELAYED",
  "title": "Рейс S71042 задержан",
  "text": "Вам доступны отель и трансфер в личном кабинете SkyCare.",
  "metadata": {
    "pnr": "C5LC6S"
  }
}
```

Для каждого входящего уведомления `skycare-bot` опрашивает все каналы из списка `channels`:
- если канал настроен — доставляет сообщение подписчику (или в `TELEGRAM_DEFAULT_CHAT_ID`);
- если канал не настроен — фиксирует `status: "standby"` без ошибок.

## 4. Подключение MAX или другого бота

### MAX

Укажите в `.env`:

```env
MAX_BOT_TOKEN=<токен-бота-MAX>
MAX_API_URL=<базовый-URL-API-MAX>
```

Адаптер `app/channels/max_bot.py` отправляет `POST {MAX_API_URL}/messages` с заголовком `Authorization: Bearer <MAX_BOT_TOKEN>`. Входящие команды `/start <PNR>` или `/start <phone>` принимаются на `POST /webhook/max`.

### Новый канал (например, VK, WhatsApp, Email)

1. Создайте файл `app/channels/<my_channel>.py`, унаследовавшись от `BotChannel` (`app/channels/base.py`).
2. Реализуйте методы `is_configured() -> bool` и `async def send(self, message: NotificationMessage) -> ChannelSendResult`.
3. Добавьте экземпляр канала в список `channels` в `app/main.py`.

## 5. Проверка работы

```bash
# Статус сервиса и каналов
curl http://127.0.0.1:8090/health
curl http://127.0.0.1:8090/channels

# Тестовая подписка (эмуляция команды /start в Telegram)
curl -X POST http://127.0.0.1:8090/webhook/telegram \
  -H "Content-Type: application/json" \
  -d '{"message":{"chat":{"id":42},"from":{"username":"demo"},"text":"/start C5LC6S"}}'

# Тестовое уведомление
curl -X POST http://127.0.0.1:8090/webhook/notify \
  -H "Content-Type: application/json" \
  -d '{"flight_number":"S71042","event_type":"FLIGHT_DELAYED","title":"Рейс задержан","text":"Доступны услуги SkyCare","metadata":{"pnr":"C5LC6S"}}'

# Журнал полученных уведомлений
curl http://127.0.0.1:8090/logs
```
