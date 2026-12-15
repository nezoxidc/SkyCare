package ru.skycare.entitlement.domain;

import java.util.List;

/** Права пассажира по всем видам услуг при данной длительности ожидания. */
public record EntitlementAssessment(int waitMinutes, DayPart dayPart, String rulesVersion,
                                    List<Entitlement> entitlements) {

    public Entitlement of(ServiceType type) {
        return entitlements.stream().filter(e -> e.serviceType() == type).findFirst()
                .orElseThrow(() -> new IllegalStateException("Нет политики для " + type));
    }
}
