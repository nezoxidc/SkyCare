package ru.skycare.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Настройки pluggable-каналов уведомлений (SMS, Telegram, MAX, generic webhook). */
@ConfigurationProperties(prefix = "skycare.notifications")
public record NotificationChannelProperties(
        String channels,
        Telegram telegram,
        Max max,
        String webhookUrl
) {
    public record Telegram(String webhookUrl, String botToken, String chatId) {}

    public record Max(String webhookUrl) {}

    public Telegram effectiveTelegram() {
        return telegram != null ? telegram : new Telegram("", "", "");
    }

    public Max effectiveMax() {
        return max != null ? max : new Max("");
    }
}
