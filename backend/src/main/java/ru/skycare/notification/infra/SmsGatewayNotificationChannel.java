package ru.skycare.notification.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.Map;
import ru.skycare.notification.application.NotificationChannel;
import ru.skycare.notification.application.NotificationMessage;

/** Канал отправки SMS / push через внешний шлюз уведомлений (SKYCARE_NOTIFICATIONS_URL -> POST /api/notifications/send). */
public class SmsGatewayNotificationChannel implements NotificationChannel {
    private final String endpoint;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public SmsGatewayNotificationChannel(String baseUrl, ObjectMapper mapper) {
        this(baseUrl, mapper, WebhookSupport.defaultClient());
    }

    public SmsGatewayNotificationChannel(String baseUrl, ObjectMapper mapper, HttpClient http) {
        String trimmed = WebhookSupport.trimUrl(baseUrl);
        this.endpoint = trimmed.isEmpty() ? null : trimmed + "/api/notifications/send";
        this.mapper = mapper;
        this.http = http;
    }

    @Override
    public String name() {
        return "sms";
    }

    @Override
    public String label() {
        return "SMS-шлюз";
    }

    @Override
    public String description() {
        return "Отправка SMS и push-уведомлений пассажирам через внешний шлюз";
    }

    @Override
    public boolean isEnabled() {
        return endpoint != null;
    }

    @Override
    public void send(NotificationMessage message) {
        if (!isEnabled() || message == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        Object legacy = message.metadata().get("legacy_channel");
        String smsChannel = (legacy instanceof String s && ("sms".equals(s) || "push".equals(s))) ? s : "sms";
        payload.put("channel", smsChannel);
        String recipient = WebhookSupport.hasText(message.phone()) ? message.phone() : message.recipient();
        payload.put("recipient", WebhookSupport.hasText(recipient) ? recipient : "passenger");
        payload.put("message", message.text());
        if (WebhookSupport.hasText(message.flightNumber())) {
            payload.put("flight_number", message.flightNumber());
        }
        Object caseId = message.metadata().get("case_id");
        if (caseId instanceof String cid && !cid.isBlank()) {
            payload.put("case_id", cid);
        }
        WebhookSupport.postJsonAsync(http, mapper, name(), endpoint, payload);
    }
}
