package ru.skycare.notification.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import ru.skycare.notification.application.NotificationChannel;
import ru.skycare.notification.application.NotificationMessage;

/** Универсальный исходящий webhook для интеграции с внешними системами оповещения. */
public class GenericWebhookNotificationChannel implements NotificationChannel {
    private final String webhookUrl;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public GenericWebhookNotificationChannel(String webhookUrl, ObjectMapper mapper) {
        this(webhookUrl, mapper, WebhookSupport.defaultClient());
    }

    public GenericWebhookNotificationChannel(String webhookUrl, ObjectMapper mapper, HttpClient http) {
        this.webhookUrl = WebhookSupport.trimUrl(webhookUrl);
        this.mapper = mapper;
        this.http = http;
    }

    @Override
    public String name() {
        return "webhook";
    }

    @Override
    public String label() {
        return "Webhook";
    }

    @Override
    public String description() {
        return "Универсальный JSON webhook для подключения любых внешних каналов";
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
