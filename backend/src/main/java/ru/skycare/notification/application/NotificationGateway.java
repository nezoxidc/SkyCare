package ru.skycare.notification.application;

import java.util.Map;

/** Исходящий порт отправки SMS / push-уведомлений во внешний шлюз. */
@FunctionalInterface
public interface NotificationGateway {
    void send(String channel, String recipient, String message, String flightNumber, String caseId);

    /**
     * Расширенная отправка с дополнительными метаданными (flight_id, flight_number, case_id,
     * phone, event_type, delay_minutes) для мгновенной маршрутизации в Telegram-боте и вебхуках.
     */
    default void sendRich(String channel, String recipient, String message, String flightNumber,
                          String caseId, Map<String, Object> extraMetadata) {
        send(channel, recipient, message, flightNumber, caseId);
    }
}
