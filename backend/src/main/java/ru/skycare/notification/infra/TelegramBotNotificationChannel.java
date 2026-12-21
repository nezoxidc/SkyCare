package ru.skycare.notification.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.Map;
import ru.skycare.notification.application.NotificationChannel;
import ru.skycare.notification.application.NotificationMessage;

/** Канал уведомлений в Telegram (webhook-адаптер skycare-bot либо прямой Telegram Bot API sendMessage). */
public class TelegramBotNotificationChannel implements NotificationChannel {
    private final String webhookUrl;
    private final String botToken;
    private final String chatId;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public TelegramBotNotificationChannel(String webhookUrl, String botToken, String chatId, ObjectMapper mapper) {
        this(webhookUrl, botToken, chatId, mapper, WebhookSupport.defaultClient());
    }

    public TelegramBotNotificationChannel(String webhookUrl, String botToken, String chatId,
                                          ObjectMapper mapper, HttpClient http) {
        this.webhookUrl = WebhookSupport.trimUrl(webhookUrl);
        this.botToken = botToken == null ? "" : botToken.trim();
        this.chatId = chatId == null ? "" : chatId.trim();
        this.mapper = mapper;
        this.http = http;
    }

    @Override
    public String name() {
        return "telegram";
    }

    @Override
    public String label() {
        return "Telegram-бот";
    }

    @Override
    public String description() {
        return "Доставка уведомлений через Telegram Bot API или webhook сервиса skycare-bot";
    }

    @Override
    public boolean isEnabled() {
        return WebhookSupport.hasText(webhookUrl)
                || (WebhookSupport.hasText(botToken) && WebhookSupport.hasText(chatId));
    }

    @Override
    public void send(NotificationMessage message) {
        if (!isEnabled() || message == null) {
            return;
        }
        if (WebhookSupport.hasText(webhookUrl)) {
            WebhookSupport.postJsonAsync(http, mapper, name(), webhookUrl, message);
            return;
        }
        String apiUrl = "https://api.telegram.org/bot" + botToken + "/sendMessage";
        String formatted = WebhookSupport.hasText(message.title())
                ? message.title() + "\n" + message.text()
                : message.text();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chat_id", chatId);
        payload.put("text", formatted);
        WebhookSupport.postJsonAsync(http, mapper, name(), apiUrl, payload);
    }
}
