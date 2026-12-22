package ru.skycare.notification.application;

/** SPI подключаемого канала отправки уведомлений. */
public interface NotificationChannel {
    String name();

    String label();

    String description();

    boolean isEnabled();

    void send(NotificationMessage message);
}
