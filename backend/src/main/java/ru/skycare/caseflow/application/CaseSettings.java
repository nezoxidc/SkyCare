package ru.skycare.caseflow.application;

import java.time.Duration;

/** Настройки обращений. Значение приходит из конфигурации (skycare.cases.*), см. AppConfig. */
public record CaseSettings(Duration tokenTtl) {}
