package ru.skycare.entitlement.domain;

import org.springframework.stereotype.Component;
import ru.skycare.common.ReasonCode;

/** Трансфер положен тем, кому положен отель: те же пороги. */
@Component
public class TransferEntitlementPolicy extends ThresholdPolicy {
    private final Rules rules;

    public TransferEntitlementPolicy(Rules rules) { this.rules = rules; }

    @Override public ServiceType type() { return ServiceType.TRANSFER; }

    @Override protected int thresholdFor(DayPart dayPart) {
        return dayPart == DayPart.NIGHT ? rules.hotelNightMinutes() : rules.hotelDayMinutes();
    }

    @Override protected ReasonCode grantedCode() { return ReasonCode.FAP82_P99_TRANSFER; }
}
