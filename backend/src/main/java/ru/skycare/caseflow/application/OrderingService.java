package ru.skycare.caseflow.application;

import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.common.ReasonCode;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.entitlement.application.EntitlementService;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;

/** Сценарии пассажира над своим обращением: заказать услугу, получить всё положенное, отказаться. */
@Service
public class OrderingService {
    private final CaseLookup lookup;
    private final ServiceIssuer issuer;
    private final ServiceOrderService lifecycle;
    private final ServiceOrderRepository orders;
    private final EntitlementService entitlements;
    private final CaseQueryService query;

    public OrderingService(CaseLookup lookup, ServiceIssuer issuer, ServiceOrderService lifecycle,
                           ServiceOrderRepository orders, EntitlementService entitlements, CaseQueryService query) {
        this.lookup = lookup;
        this.issuer = issuer;
        this.lifecycle = lifecycle;
        this.orders = orders;
        this.entitlements = entitlements;
        this.query = query;
    }

    public ServiceOrder order(String caseId, ServiceType type, String actor) {
        if (type == null) throw new AppException(ErrorCode.BAD_REQUEST, "Нужно поле service_type");
        Case c = lookup.requireCase(caseId);
        return issuer.issue(c, lookup.flightOf(c), type, actor);
    }

    /** Выдаёт всё положенное, что ещё не выдано; остальное не трогает. */
    public CaseDetails issueAll(String caseId, String actor) {
        Case c = lookup.requireCase(caseId);
        Flight flight = lookup.flightOf(c);
        for (ServiceType type : ServiceType.values()) {
            boolean entitled = entitlements.evaluate(flight.scheduledDeparture(), flight.delayMinutes(), type).entitled();
            if (entitled && orders.findActive(c.id(), type).isEmpty()) {
                issuer.issue(c, flight, type, actor);
            }
        }
        return query.details(c);
    }

    /** Отказ пассажира: услуга снимается, ресурс возвращается партнёру. */
    public CaseDetails refuse(String caseId, String serviceId, String actor) {
        Case c = lookup.requireCase(caseId);
        ServiceOrder order = lifecycle.get(serviceId);
        if (!order.caseId().equals(c.id())) {
            throw new AppException(ErrorCode.SERVICE_NOT_FOUND, "Услуга не найдена");
        }
        lifecycle.cancel(order, ReasonCode.PASSENGER_REFUSED, actor);
        return query.details(c);
    }
}
