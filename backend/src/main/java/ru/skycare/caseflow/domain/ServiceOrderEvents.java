package ru.skycare.caseflow.domain;

import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.domain.ServiceType;

/** События жизненного цикла услуги. Их слушают журнал и (позже) уведомления. */
public final class ServiceOrderEvents {
    private ServiceOrderEvents() {}

    /** К чему относится событие. Поля могут быть null (например, проверка по неизвестному талону). */
    public record Ctx(String caseId, String serviceId, ServiceType serviceType, String flightId,
                      String flightNumber) {}

    public record ServiceIssued(Ctx ctx, String actor, String providerName, String reference) {}

    public record ServiceManualRequired(Ctx ctx, String actor, String note) {}

    public record ServiceRedeemed(Ctx ctx, String actor, String checkpoint) {}

    public record ServiceCompleted(Ctx ctx, String actor) {}

    public record ServiceCancelled(Ctx ctx, String actor, ReasonCode reason) {}

    public record VerifyPerformed(Ctx ctx, String actor, boolean allowed, ReasonCode reason, String checkpoint) {}
}
