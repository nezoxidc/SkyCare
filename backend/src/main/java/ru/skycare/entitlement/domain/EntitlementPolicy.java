package ru.skycare.entitlement.domain;

/** Правило права для одного вида услуги. Новая услуга = новая политика, остальной код не меняется. */
public interface EntitlementPolicy {
    ServiceType type();

    Entitlement evaluate(int waitMinutes, DayPart dayPart);
}
