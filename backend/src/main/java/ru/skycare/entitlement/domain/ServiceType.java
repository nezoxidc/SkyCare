package ru.skycare.entitlement.domain;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum ServiceType {
    HOTEL, TRANSFER, BAGGAGE;

    @JsonValue
    public String value() { return name().toLowerCase(Locale.ROOT); }
}
