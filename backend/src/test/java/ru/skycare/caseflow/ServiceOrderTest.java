package ru.skycare.caseflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceStatus;
import ru.skycare.common.ReasonCode;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.entitlement.domain.ServiceType;

/** Машина состояний услуги: недопустимые переходы невозможны. */
class ServiceOrderTest {
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-10-20T15:00:00");

    private static ServiceOrder issued() {
        return ServiceOrder.open(1, "CASE-0001", ServiceType.HOTEL, ReasonCode.FAP82_P99_HOTEL,
                Allocation.issued("HT-01", "Отель", "адрес", "BRN-0001", "HT-01|2026-10-20", "note"), NOW);
    }

    private static ServiceOrder manual() {
        return ServiceOrder.open(2, "CASE-0001", ServiceType.HOTEL, ReasonCode.FAP82_P99_HOTEL,
                Allocation.manualRequired(ReasonCode.NO_QUOTA, "нет мест"), NOW);
    }

    private static ErrorCode codeOf(Runnable action) {
        return assertThrows(AppException.class, action::run).code();
    }

    @Test
    void happyPath() {
        ServiceOrder o = issued();
        assertEquals("SRV-0001", o.id());
        assertEquals(ServiceStatus.ISSUED, o.status());
        o.redeem(NOW);
        assertEquals(ServiceStatus.REDEEMED, o.status());
        o.complete(NOW);
        assertEquals(ServiceStatus.COMPLETED, o.status());
    }

    @Test
    void cannotRedeemTwice() {
        ServiceOrder o = issued();
        o.redeem(NOW);
        assertEquals(ErrorCode.ALREADY_REDEEMED, codeOf(() -> o.redeem(NOW)));
    }

    @Test
    void cannotCompleteBeforeRedeem() {
        assertEquals(ErrorCode.INVALID_STATE, codeOf(() -> issued().complete(NOW)));
    }

    @Test
    void cannotCancelAfterRedeem() {
        ServiceOrder o = issued();
        o.redeem(NOW);
        assertEquals(ErrorCode.ALREADY_REDEEMED, codeOf(() -> o.cancel(ReasonCode.PASSENGER_REFUSED)));
    }

    @Test
    void cancelledIsFinal() {
        ServiceOrder o = issued();
        o.cancel(ReasonCode.DELAY_REDUCED);
        assertEquals(ReasonCode.DELAY_REDUCED, o.reasonCode());
        assertEquals(ErrorCode.SERVICE_CANCELLED, codeOf(() -> o.cancel(ReasonCode.PASSENGER_REFUSED)));
        assertEquals(ErrorCode.SERVICE_CANCELLED, codeOf(() -> o.redeem(NOW)));
        assertEquals(ErrorCode.SERVICE_CANCELLED, codeOf(() -> o.complete(NOW)));
    }

    @Test
    void manualRequiredCannotBeRedeemedButCanBeCancelled() {
        ServiceOrder o = manual();
        assertEquals(ServiceStatus.MANUAL_REQUIRED, o.status());
        assertEquals(ReasonCode.NO_QUOTA, o.reasonCode());
        assertEquals(ErrorCode.INVALID_STATE, codeOf(() -> o.redeem(NOW)));
        o.cancel(ReasonCode.PASSENGER_REFUSED);
        assertEquals(ServiceStatus.CANCELLED, o.status());
    }
}
