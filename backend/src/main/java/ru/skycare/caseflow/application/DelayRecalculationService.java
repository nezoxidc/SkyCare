package ru.skycare.caseflow.application;

import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.caseflow.domain.ServiceStatus;
import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.application.EntitlementService;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightEvents.FlightDelayUpdated;

/**
 * Реакция на изменение задержки: услуги, которые перестали быть положенными и ещё не оказаны, снимаются.
 * Уже оказанные (redeemed/completed) не трогаем.
 */
@Service
public class DelayRecalculationService {
    public static final int ORDER = 20;

    private final CaseLookup lookup;
    private final CaseRepository cases;
    private final ServiceOrderRepository orders;
    private final EntitlementService entitlements;
    private final ServiceOrderService lifecycle;

    public DelayRecalculationService(CaseLookup lookup, CaseRepository cases, ServiceOrderRepository orders,
                                     EntitlementService entitlements, ServiceOrderService lifecycle) {
        this.lookup = lookup;
        this.cases = cases;
        this.orders = orders;
        this.entitlements = entitlements;
        this.lifecycle = lifecycle;
    }

    @EventListener
    @Order(DelayRecalculationService.ORDER)   // после журнала: сначала «задержка изменена», потом «услуга снята»
    public void onDelayUpdated(FlightDelayUpdated event) {
        Flight flight = lookup.requireFlight(event.flightId());
        for (Case c : cases.findByFlightId(flight.id())) {
            for (ServiceOrder order : orders.findByCaseId(c.id())) {
                boolean stillEntitled = entitlements
                        .evaluate(flight.scheduledDeparture(), flight.delayMinutes(), order.serviceType()).entitled();
                if (order.status() == ServiceStatus.ISSUED && !stillEntitled) {
                    lifecycle.cancel(order, ReasonCode.DELAY_REDUCED, event.actor());
                }
            }
        }
    }
}
