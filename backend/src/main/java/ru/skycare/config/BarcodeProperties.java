package ru.skycare.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Базовый URL сервиса генерации штрихкодов (эмулятор). */
@ConfigurationProperties(prefix = "skycare.barcodes")
public record BarcodeProperties(String baseUrl) {}
