package ru.skycare.notification.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Общий неблокирующий HTTP POST helper для каналов уведомлений. */
final class WebhookSupport {
    private static final Logger log = LoggerFactory.getLogger(WebhookSupport.class);

    private WebhookSupport() {}

    static HttpClient defaultClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    static void postJsonAsync(HttpClient http, ObjectMapper mapper, String channelName, String url, Object payload) {
        if (url == null || url.isBlank()) {
            return;
        }
        try {
            String json = mapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .whenComplete((resp, err) -> {
                        if (err != null) {
                            log.warn("Notification channel '{}' unavailable ({}): {}",
                                    channelName, url, err.getMessage());
                        } else if (resp.statusCode() >= 400) {
                            log.warn("Notification channel '{}' returned HTTP {} from {}",
                                    channelName, resp.statusCode(), url);
                        }
                    });
        } catch (Exception e) {
            log.warn("Notification channel '{}' failed to serialize/send to {}: {}",
                    channelName, url, e.getMessage());
        }
    }

    static String trimUrl(String raw) {
        return raw == null ? "" : raw.trim().replaceAll("/+$", "");
    }

    static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
