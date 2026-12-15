package ru.skycare.entitlement.domain;

import org.springframework.stereotype.Component;
import ru.skycare.common.ReasonCode;

@Component
public class HotelEntitlementPolicy extends ThresholdPolicy {
    private final Rules rules;

    public HotelEntitlementPolicy(Rules rules) { this.rules = rules; }

    @Override public ServiceType type() { return ServiceType.HOTEL; }

    @Override protected int thresholdFor(DayPart dayPart) {
        return dayPart == DayPart.NIGHT ? rules.hotelNightMinutes() : rules.hotelDayMinutes();
    }

    @Override protected ReasonCode grantedCode() { return ReasonCode.FAP82_P99_HOTEL; }
}
