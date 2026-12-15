package ru.skycare.entitlement.domain;

import org.springframework.stereotype.Component;
import ru.skycare.common.ReasonCode;

@Component
public class BaggageEntitlementPolicy extends ThresholdPolicy {
    private final Rules rules;

    public BaggageEntitlementPolicy(Rules rules) { this.rules = rules; }

    @Override public ServiceType type() { return ServiceType.BAGGAGE; }

    @Override protected int thresholdFor(DayPart dayPart) { return rules.baggageMinutes(); }

    @Override protected ReasonCode grantedCode() { return ReasonCode.FAP82_BAGGAGE; }

    @Override protected boolean mentionsDayPart() { return false; }
}
