package ru.skycare.caseflow.domain;

import java.time.LocalDateTime;
import ru.skycare.common.ReasonCode;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.entitlement.domain.ServiceType;

/**
 * Выданная пассажиру услуга. Статус меняют только методы redeem / complete / cancel —
 * они же защищают допустимые переходы, поэтому «сломать» жизненный цикл снаружи нельзя.
 */
public final class ServiceOrder {
    private final String id;
    private final int number;
    private final String caseId;
    private final ServiceType serviceType;
    private ServiceStatus status;
    private ReasonCode reasonCode;
    private String providerId;
    private String providerName;
    private String providerAddress;
    private String reference;
    private String resourceRef;
    private String note;
    private LocalDateTime scheduledAt;
    private LocalDateTime issuedAt;
    private LocalDateTime redeemedAt;
    private LocalDateTime completedAt;

    private ServiceOrder(int number, String caseId, ServiceType serviceType) {
        this.id = String.format("SRV-%04d", number);
        this.number = number;
        this.caseId = caseId;
        this.serviceType = serviceType;
    }

    /** Создаёт услугу по итогу выделения ресурса: issued либо manual_required. */
    public static ServiceOrder open(int number, String caseId, ServiceType type, ReasonCode entitlementReason,
                                    Allocation allocation, LocalDateTime now) {
        ServiceOrder o = new ServiceOrder(number, caseId, type);
        o.note = allocation.note();
        if (allocation.manualRequired()) {
            o.status = ServiceStatus.MANUAL_REQUIRED;
            o.reasonCode = allocation.reasonCode();
        } else {
            o.status = ServiceStatus.ISSUED;
            o.reasonCode = entitlementReason;
            o.providerId = allocation.providerId();
            o.providerName = allocation.providerName();
            o.providerAddress = allocation.providerAddress();
            o.reference = allocation.reference();
            o.resourceRef = allocation.resourceRef();
            o.issuedAt = now;
        }
        return o;
    }

    /** Фиксация факта: заселение, посадка, приём багажа. */
    public void redeem(LocalDateTime now) {
        switch (status) {
            case ISSUED -> { }
            case REDEEMED, COMPLETED -> throw new AppException(ErrorCode.ALREADY_REDEEMED, "Услуга уже оказана");
            case CANCELLED -> throw new AppException(ErrorCode.SERVICE_CANCELLED, "Услуга снята");
            default -> throw invalidState();
        }
        status = ServiceStatus.REDEEMED;
        redeemedAt = now;
    }

    /** Закрытие: выезд, высадка, выдача багажа. Только после redeem. */
    public void complete(LocalDateTime now) {
        switch (status) {
            case REDEEMED -> { }
            case COMPLETED -> throw new AppException(ErrorCode.ALREADY_REDEEMED, "Услуга уже закрыта");
            case CANCELLED -> throw new AppException(ErrorCode.SERVICE_CANCELLED, "Услуга снята");
            default -> throw new AppException(ErrorCode.INVALID_STATE,
                    "Закрыть можно только оказанную услугу, сейчас: " + status.value());
        }
        status = ServiceStatus.COMPLETED;
        completedAt = now;
    }

    /** Снятие услуги (отказ пассажира, сокращение задержки). Оказанную услугу снять нельзя. */
    public void cancel(ReasonCode reason) {
        switch (status) {
            case ISSUED, MANUAL_REQUIRED -> { }
            case CANCELLED -> throw new AppException(ErrorCode.SERVICE_CANCELLED, "Услуга уже снята");
            default -> throw new AppException(ErrorCode.ALREADY_REDEEMED, "Услуга уже оказана, снять нельзя");
        }
        status = ServiceStatus.CANCELLED;
        reasonCode = reason;
    }

    /** Вызывается после того, как партнёр вернул ресурс. */
    public void clearResource() { resourceRef = null; }

    private AppException invalidState() {
        return new AppException(ErrorCode.INVALID_STATE, "Услуга в статусе " + status.value());
    }

    public String id() { return id; }
    public int number() { return number; }
    public String caseId() { return caseId; }
    public ServiceType serviceType() { return serviceType; }
    public ServiceStatus status() { return status; }
    public ReasonCode reasonCode() { return reasonCode; }
    public String providerId() { return providerId; }
    public String providerName() { return providerName; }
    public String providerAddress() { return providerAddress; }
    public String reference() { return reference; }
    public String resourceRef() { return resourceRef; }
    public String note() { return note; }
    public LocalDateTime scheduledAt() { return scheduledAt; }
    public LocalDateTime issuedAt() { return issuedAt; }
    public LocalDateTime redeemedAt() { return redeemedAt; }
    public LocalDateTime completedAt() { return completedAt; }
}
