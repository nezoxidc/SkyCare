package ru.skycare.flight.domain;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum DelaySource {
    MANUAL, BOARD;

    @JsonValue
    public String value() { return name().toLowerCase(Locale.ROOT); }
}
