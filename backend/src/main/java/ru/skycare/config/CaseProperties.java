package ru.skycare.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "skycare.cases")
public record CaseProperties(@Min(1) int tokenTtlMinutes) {}
