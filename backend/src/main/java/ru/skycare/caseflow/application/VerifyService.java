package ru.skycare.caseflow.application;

import java.util.Optional;
import org.springframework.stereotype.Service;
import ru.skycare.boardingpass.application.BoardingPassService;
import ru.skycare.boardingpass.domain.BoardingPass;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderEvents;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.common.ReasonCode;
import ru.skycare.common.event.DomainEventPublisher;
import ru.skycare.entitlement.application.EntitlementService;
import ru.skycare.entitlement.domain.Entitlement;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

/** Проверка права у стойки партнёра: ничего не меняет, только отвечает allow/deny и пишет событие. */
@Service
public class VerifyService {
    private final BoardingPassService passes;
    private final FlightRepository flights;
    private final CaseRepository cases;
    private final ServiceOrderRepository orders;
    private final EntitlementService entitlements;
    private final DomainEventPublisher events;

    public VerifyService(BoardingPassService passes, FlightRepository flights, CaseRepository cases,
                         ServiceOrderRepository orders, EntitlementService entitlements,
                         DomainEventPublisher events) {
        this.passes = passes;
        this.flights = flights;
        this.cases = cases;
        this.orders = orders;
        this.entitlements = entitlements;
        this.events = events;
    }

    public VerifyResult verify(String barcode, ServiceType type, String checkpoint, String actor) {
        BoardingPass pass = passes.parse(barcode);
        Flight flight = flights.findByNumberAndDate(pass.carrier(), pass.flightNumber(), pass.flightDate())
                .orElse(null);
        Case c = flight == null ? null : cases.findByKey(Case.naturalKey(flight.id(), pass)).orElse(null);
        VerifyResult result = c == null
                ? new VerifyResult(Decision.DENY, ReasonCode.CASE_NOT_FOUND,
                        "Обращение не найдено: пассажир не сканировал талон на терминале", null, null, null)
                : decide(c, flight, type);
        publish(result, type, checkpoint, actor);
        return result;
    }

    private VerifyResult decide(Case c, Flight flight, ServiceType type) {
        Optional<ServiceOrder> found = orders.findActive(c.id(), type);
        if (found.isEmpty()) found = orders.findLast(c.id(), type);   // например, снятую
        if (found.isEmpty()) {
            Entitlement right = entitlements.evaluate(flight.scheduledDeparture(), flight.delayMinutes(), type);
            return right.entitled()
                    ? deny(ReasonCode.MANUAL_REQUIRED, "Услуга не оформлена, обратитесь к сотруднику авиакомпании",
                            null, c, flight)
                    : deny(ReasonCode.NOT_ENTITLED, right.explanation(), null, c, flight);
        }
        ServiceOrder s = found.get();
        return switch (s.status()) {
            case ISSUED -> new VerifyResult(Decision.ALLOW, ReasonCode.OK, okMessage(s), s, c, flight);
            case REDEEMED -> type == ServiceType.BAGGAGE
                    ? new VerifyResult(Decision.ALLOW, ReasonCode.READY_FOR_PICKUP, "Багаж принят, можно выдавать",
                            s, c, flight)
                    : deny(ReasonCode.ALREADY_REDEEMED, "Услуга уже оказана", s, c, flight);
            case COMPLETED -> deny(ReasonCode.ALREADY_COMPLETED, "Услуга уже закрыта", s, c, flight);
            case CANCELLED -> deny(ReasonCode.SERVICE_CANCELLED, "Услуга снята", s, c, flight);
            case MANUAL_REQUIRED -> deny(ReasonCode.MANUAL_REQUIRED, "Нужен сотрудник авиакомпании", s, c, flight);
        };
    }

    private static VerifyResult deny(ReasonCode reason, String message, ServiceOrder s, Case c, Flight f) {
        return new VerifyResult(Decision.DENY, reason, message, s, c, f);
    }

    private static String okMessage(ServiceOrder s) {
        return switch (s.serviceType()) {
            case HOTEL -> "Бронь подтверждена: " + s.providerName() + ", " + s.reference();
            case TRANSFER -> "Место в трансфере подтверждено: " + s.reference();
            case BAGGAGE -> "Приём багажа разрешён: " + s.reference();
        };
    }

    private void publish(VerifyResult r, ServiceType type, String checkpoint, String actor) {
        ServiceOrderEvents.Ctx ctx = new ServiceOrderEvents.Ctx(r.caze() == null ? null : r.caze().id(),
                r.service() == null ? null : r.service().id(), type, r.flight() == null ? null : r.flight().id(),
                r.flight() == null ? null : r.flight().flightNumber());
        events.publish(new ServiceOrderEvents.VerifyPerformed(ctx, actor, r.decision() == Decision.ALLOW, r.reason(),
                checkpoint));
    }
}
