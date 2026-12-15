package ru.skycare.caseflow.web;

import java.time.LocalDateTime;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceStatus;
import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.domain.ServiceType;

public record ServiceResponse(String id, String caseId, ServiceType serviceType, ServiceStatus status,
                              String providerId, String providerName, String providerAddress, String reference,
                              LocalDateTime scheduledAt, LocalDateTime issuedAt, LocalDateTime redeemedAt,
                              LocalDateTime completedAt, ReasonCode reasonCode, String note) {

    static ServiceResponse from(ServiceOrder o) {
        return new ServiceResponse(o.id(), o.caseId(), o.serviceType(), o.status(), o.providerId(), o.providerName(),
                o.providerAddress(), o.reference(), o.scheduledAt(), o.issuedAt(), o.redeemedAt(), o.completedAt(),
                o.reasonCode(), o.note());
    }
}
