package ru.skycare.report.web;

import java.util.LinkedHashMap;
import java.util.Map;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.report.application.Summary;

public record SummaryResponse(int flightsDelayed, int casesTotal, int servicesIssued, int servicesRedeemed,
                              int manualRequired, Map<String, Integer> byServiceType) {

    static SummaryResponse from(Summary s) {
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (Map.Entry<ServiceType, Integer> e : s.byServiceType().entrySet()) byType.put(e.getKey().value(), e.getValue());
        return new SummaryResponse(s.flightsDelayed(), s.casesTotal(), s.servicesIssued(), s.servicesRedeemed(),
                s.manualRequired(), byType);
    }
}
