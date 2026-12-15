package ru.skycare.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Пороги ФАП-82 из application.properties (skycare.rules.*). Неверные значения не дают приложению стартовать. */
@Validated
@ConfigurationProperties(prefix = "skycare.rules")
public record RulesProperties(@NotBlank String version, @Min(0) int hotelDayMinutes, @Min(0) int hotelNightMinutes,
                              @Min(0) int baggageMinutes, @Min(0) int nightStartHour, @Min(0) int nightEndHour) {}
