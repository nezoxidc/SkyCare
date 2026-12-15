package ru.skycare.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Настройки подключения к внешним API партнёров (отели, трансферы, камера хранения). */
@ConfigurationProperties(prefix = "skycare.partners")
public record PartnerEmulatorProperties(
        String baseUrl,
        Integer connectTimeoutMs,
        Integer readTimeoutMs
) {
    public int effectiveConnectTimeoutMs() {
        return connectTimeoutMs != null && connectTimeoutMs > 0 ? connectTimeoutMs : 2000;
    }

    public int effectiveReadTimeoutMs() {
        return readTimeoutMs != null && readTimeoutMs > 0 ? readTimeoutMs : 5000;
    }
}
