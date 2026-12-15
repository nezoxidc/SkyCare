package ru.skycare.caseflow.domain;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum CaseStatus {
    ACTIVE;

    @JsonValue
    public String value() { return name().toLowerCase(Locale.ROOT); }
}
