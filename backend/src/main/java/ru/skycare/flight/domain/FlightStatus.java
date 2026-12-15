package ru.skycare.flight.domain;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum FlightStatus {
    SCHEDULED, DELAYED;   // DEPARTED появится вместе с методом, который его выставляет

    @JsonValue
    public String value() { return name().toLowerCase(Locale.ROOT); }
}
