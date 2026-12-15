package ru.skycare.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "skycare.dcs")
public record DcsProperties(@NotBlank String apiKey) {}
