package ru.skycare.notification.application;

/** Описание состояния канала уведомлений для панели администратора. */
public record NotificationChannelInfo(
        String name,
        String label,
        String description,
        boolean enabled,
        boolean selected
) {}
