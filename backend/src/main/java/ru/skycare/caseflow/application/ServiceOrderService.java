package ru.skycare.caseflow.application;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderEvents;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.common.ReasonCode;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.common.event.DomainEventPublisher;

/** Операции над уже выданной услугой: оказана, закрыта, снята. Правила переходов — в самой сущности. */
@Service
public class ServiceOrderService {
    private final ServiceOrderRepository orders;
    private final CaseLookup lookup;
    private final ProvisionerRegistry provisioners;
    private final DomainEventPublisher events;
    private final Clock clock;

    public ServiceOrderService(ServiceOrderRepository orders, CaseLookup lookup, ProvisionerRegistry provisioners,
                               DomainEventPublisher events, Clock clock) {
        this.orders = orders;
        this.lookup = lookup;
        this.provisioners = provisioners;
        this.events = events;
        this.clock = clock;
    }

    public ServiceOrder get(String serviceId) {
        return orders.findById(serviceId)
                .orElseThrow(() -> new AppException(ErrorCode.SERVICE_NOT_FOUND, "Услуга не найдена"));
    }

    public ServiceOrder redeem(String serviceId, String checkpoint, String actor) {
        ServiceOrder order = get(serviceId);
        order.redeem(now());
        orders.save(order);
        events.publish(new ServiceOrderEvents.ServiceRedeemed(lookup.contextOf(order), actor, checkpoint));
        return order;
    }

    public ServiceOrder complete(String serviceId, String actor) {
        ServiceOrder order = get(serviceId);
        order.complete(now());
        orders.save(order);
        events.publish(new ServiceOrderEvents.ServiceCompleted(lookup.contextOf(order), actor));
        return order;
    }

    /** Снятие услуги с возвратом ресурса партнёру. Сначала проверка перехода — ресурс возвращаем только если можно снять. */
    public void cancel(ServiceOrder order, ReasonCode reason, String actor) {
        order.cancel(reason);
        provisioners.release(order);
        orders.save(order);
        events.publish(new ServiceOrderEvents.ServiceCancelled(lookup.contextOf(order), actor, reason));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }
}
