package ru.skycare.notification.application;

/** Исходящий порт отправки SMS / push-уведомлений во внешний шлюз. */
public interface NotificationGateway {
    void send(String channel, String recipient, String message, String flightNumber, String caseId);
}
