package ru.skycare.notification.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import ru.skycare.notification.application.NotificationChannel;
import ru.skycare.notification.application.NotificationMessage;

/** Канал уведомлений в мессенджер MAX через webhook-адаптер. */
public class MaxBotNotificationChannel implements NotificationChannel {
    private final String webhookUrl;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public MaxBotNotificationChannel(String webhookUrl, ObjectMapper mapper) {
        this(webhookUrl, mapper, WebhookSupport.defaultClient());
    }

    public MaxBotNotificationChannel(String webhookUrl, ObjectMapper mapper, HttpClient http) {
        this.webhookUrl = WebhookSupport.trimUrl(webhookUrl);
        this.mapper = mapper;
        this.http = http;
    }

    @Override
    public String name() {
        return "max";
    }

    @Override
    public String label() {
        return "MAX-бот";
    }

    @Override
    public String description() {
        return "Доставка уведомлений в мессенджер MAX через webhook-адаптер";
    }

    @Override
    public boolean isEnabled() {
        return WebhookSupport.hasText(webhookUrl);
    }

    @Override
    public void send(NotificationMessage message) {
        if (!isEnabled() || message == null) {
            return;
        }
        WebhookSupport.postJsonAsync(http, mapper, name(), webhookUrl, message);
    }
}
