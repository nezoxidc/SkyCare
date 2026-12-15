package ru.skycare.dcs.application;

/** Настройки аутентификации поставщика DCS (API-ключ для интеграционного шлюза). */
public record DcsIngestSettings(String apiKey) {}
