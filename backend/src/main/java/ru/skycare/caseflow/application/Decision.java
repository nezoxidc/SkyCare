package ru.skycare.caseflow.application;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum Decision {
    ALLOW, DENY;

    @JsonValue
    public String value() { return name().toLowerCase(Locale.ROOT); }
}
