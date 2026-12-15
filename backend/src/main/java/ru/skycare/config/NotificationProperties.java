package ru.skycare.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "skycare.integrations")
public record NotificationProperties(String notificationsUrl) {}
