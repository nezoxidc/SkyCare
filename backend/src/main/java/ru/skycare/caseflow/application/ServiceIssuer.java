package ru.skycare.caseflow.application;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderEvents;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.common.event.DomainEventPublisher;
import ru.skycare.common.id.Sequences;
import ru.skycare.entitlement.application.EntitlementService;
import ru.skycare.entitlement.domain.Entitlement;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;

/** Выдача одной услуги: проверить право → выделить ресурс у партнёра → сохранить → сообщить событием. */
@Service
public class ServiceIssuer {
    private final EntitlementService entitlements;
    private final ServiceOrderRepository orders;
    private final ProvisionerRegistry provisioners;
    private final Sequences ids;
    private final Clock clock;
    private final DomainEventPublisher events;

    public ServiceIssuer(EntitlementService entitlements, ServiceOrderRepository orders,
                         ProvisionerRegistry provisioners, Sequences ids, Clock clock, DomainEventPublisher events) {
        this.entitlements = entitlements;
        this.orders = orders;
        this.provisioners = provisioners;
        this.ids = ids;
        this.clock = clock;
        this.events = events;
    }

    public ServiceOrder issue(Case c, Flight flight, ServiceType type, String actor) {
        Entitlement right = entitlements.evaluate(flight.scheduledDeparture(), flight.delayMinutes(), type);
        if (!right.entitled()) {
            throw new AppException(ErrorCode.NOT_ENTITLED, right.explanation(), Map.of("service_type", type.value()));
        }
        if (orders.findActive(c.id(), type).isPresent()) {
            throw alreadyIssued(type);
        }

        int number = ids.next("SRV");
        Allocation allocation = provisioners.allocate(type, c, flight, number);
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        ServiceOrder order = ServiceOrder.open(number, c.id(), type, right.reasonCode(), allocation, now);

        if (!orders.addIfNoActive(order)) {   // параллельный запрос успел выдать ту же услугу
            provisioners.release(order);
            throw alreadyIssued(type);
        }

        ServiceOrderEvents.Ctx ctx = new ServiceOrderEvents.Ctx(c.id(), order.id(), type, flight.id(),
                flight.flightNumber());
        events.publish(allocation.manualRequired()
                ? new ServiceOrderEvents.ServiceManualRequired(ctx, actor, order.note())
                : new ServiceOrderEvents.ServiceIssued(ctx, actor, order.providerName(), order.reference()));
        return order;
    }

    private static AppException alreadyIssued(ServiceType type) {
        return new AppException(ErrorCode.ALREADY_ISSUED, "Услуга уже выдана по этому посадочному",
                Map.of("service_type", type.value()));
    }
}
