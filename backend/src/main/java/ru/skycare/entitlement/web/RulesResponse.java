package ru.skycare.entitlement.web;

import ru.skycare.entitlement.domain.Rules;

public record RulesResponse(String version, int hotelDayMinutes, int hotelNightMinutes, int baggageMinutes,
                            int nightStartHour, int nightEndHour) {

    static RulesResponse from(Rules r) {
        return new RulesResponse(r.version(), r.hotelDayMinutes(), r.hotelNightMinutes(), r.baggageMinutes(),
                r.nightStartHour(), r.nightEndHour());
    }
}
