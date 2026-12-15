package ru.skycare.caseflow.web;

import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.domain.DayPart;
import ru.skycare.entitlement.domain.Entitlement;
import ru.skycare.entitlement.domain.ServiceType;

public record EntitlementResponse(ServiceType serviceType, boolean entitled, int waitMinutes, int thresholdMinutes,
                                  DayPart dayPart, ReasonCode reasonCode, String explanation) {

    static EntitlementResponse from(Entitlement e) {
        return new EntitlementResponse(e.serviceType(), e.entitled(), e.waitMinutes(), e.thresholdMinutes(),
                e.dayPart(), e.reasonCode(), e.explanation());
    }
}
