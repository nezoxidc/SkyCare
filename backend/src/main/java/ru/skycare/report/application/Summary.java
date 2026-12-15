package ru.skycare.report.application;

import java.util.Map;
import ru.skycare.entitlement.domain.ServiceType;

public record Summary(int flightsDelayed, int casesTotal, int servicesIssued, int servicesRedeemed,
                      int manualRequired, Map<ServiceType, Integer> byServiceType) {}
