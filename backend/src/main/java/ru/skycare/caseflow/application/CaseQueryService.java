package ru.skycare.caseflow.application;

import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.entitlement.application.EntitlementService;
import ru.skycare.flight.domain.Flight;

/** Собирает полное представление обращения. Права считаются заново при каждом чтении — они зависят от задержки. */
@Service
public class CaseQueryService {
    private final CaseLookup lookup;
    private final ServiceOrderRepository orders;
    private final EntitlementService entitlements;

    public CaseQueryService(CaseLookup lookup, ServiceOrderRepository orders, EntitlementService entitlements) {
        this.lookup = lookup;
        this.orders = orders;
        this.entitlements = entitlements;
    }

    public CaseDetails details(String caseId) {
        return details(lookup.requireCase(caseId));
    }

    public CaseDetails details(Case c) {
        Flight flight = lookup.flightOf(c);
        return new CaseDetails(c, flight, entitlements.assess(flight.scheduledDeparture(), flight.delayMinutes()),
                orders.findByCaseId(c.id()));
    }
}
