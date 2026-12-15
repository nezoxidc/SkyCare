package ru.skycare.auth.domain;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum Role {
    PASSENGER_TERMINAL, AIRLINE_STAFF, HOTEL, DRIVER, STORAGE, DCS_PROVIDER, ADMIN;

    @JsonValue
    public String value() { return name().toLowerCase(Locale.ROOT); }
}
