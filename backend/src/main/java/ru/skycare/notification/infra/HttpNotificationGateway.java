package ru.skycare.notification.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.skycare.notification.application.NotificationGateway;

/**
 * Лёгкий неблокирующий HTTP-клиент внешнего шлюза уведомлений (POST {url}/api/notifications/send).
 * При пустом URL или недоступности шлюза работает как graceful no-op и никогда не ломает основной запрос.
 */
public class HttpNotificationGateway implements NotificationGateway {
    private static final Logger log = LoggerFactory.getLogger(HttpNotificationGateway.class);

    private final String endpoint;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public HttpNotificationGateway(String baseUrl, ObjectMapper mapper) {
        String trimmed = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.endpoint = trimmed.isEmpty() ? null : trimmed + "/api/notifications/send";
        this.mapper = mapper;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    @Override
    public void send(String channel, String recipient, String message, String flightNumber, String caseId) {
        if (endpoint == null) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("channel", channel == null || channel.isBlank() ? "sms" : channel);
            payload.put("recipient", recipient == null || recipient.isBlank() ? "passenger" : recipient);
            payload.put("message", message);
            if (flightNumber != null) {
                payload.put("flight_number", flightNumber);
            }
            if (caseId != null) {
                payload.put("case_id", caseId);
            }
            String json = mapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .whenComplete((resp, err) -> {
                        if (err != null) {
                            log.warn("Notification gateway unavailable ({}): {}", endpoint, err.getMessage());
                        } else if (resp.statusCode() >= 400) {
                            log.warn("Notification gateway returned HTTP {} from {}", resp.statusCode(), endpoint);
                        }
                    });
        } catch (Exception e) {
            log.warn("Failed to dispatch notification to {}: {}", endpoint, e.getMessage());
        }
    }
}
