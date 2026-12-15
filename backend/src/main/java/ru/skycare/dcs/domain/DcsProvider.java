package ru.skycare.dcs.domain;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/**
 * Системы регистрации пассажиров и багажа (DCS — Departure Control System),
 * из которых SkyCare получает и проверяет сведения о посадочных талонах.
 */
public enum DcsProvider {
    S7_DCS,
    ASTRA_DCS,
    LEONARDO,
    SIRENA,
    AMADEUS_ALTEA;

    @JsonValue
    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }
}
