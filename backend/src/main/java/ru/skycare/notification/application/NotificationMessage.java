package ru.skycare.notification.application;

import java.time.LocalDate;
import java.util.Map;

/** Универсальное сообщение для pluggable-каналов уведомлений (SMS, Telegram, MAX, webhook). */
public record NotificationMessage(
        String recipient,
        String phone,
        String flightNumber,
        LocalDate flightDate,
        String eventType,
        String title,
        String text,
        Map<String, Object> metadata
) {
    public NotificationMessage {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
