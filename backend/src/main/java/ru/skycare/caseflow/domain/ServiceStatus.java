package ru.skycare.caseflow.domain;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Жизненный цикл услуги: issued → redeemed → completed; issued/manual_required → cancelled. */
public enum ServiceStatus {
    ISSUED, REDEEMED, COMPLETED, CANCELLED, MANUAL_REQUIRED;

    /** Занимает ли услуга «слот» пассажира (вторую такую же выдать нельзя). */
    public boolean isActive() { return this != CANCELLED; }

    @JsonValue
    public String value() { return name().toLowerCase(Locale.ROOT); }
}
