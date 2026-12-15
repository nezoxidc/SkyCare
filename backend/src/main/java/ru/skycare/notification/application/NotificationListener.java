package ru.skycare.notification.application;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceIssued;
import ru.skycare.dcs.application.DcsService;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightEvents.FlightDelayUpdated;
import ru.skycare.flight.domain.FlightRepository;

/**
 * Подписчик доменных событий для отправки уведомлений во внешний SMS/push-шлюз.
 * Номер телефона пассажира берётся напрямую из посадочного талона (BCBP / DCS).
 */
@Service
public class NotificationListener {
    public static final int ORDER = 30;
    private static final int MAX_DELAY_RECIPIENTS = 50;

    private final NotificationGateway gateway;
    private final CaseRepository cases;
    private final FlightRepository flights;
    private final DcsService dcs;

    public NotificationListener(NotificationGateway gateway) {
        this(gateway, null, null, null);
    }

    @Autowired
    public NotificationListener(NotificationGateway gateway, CaseRepository cases,
                                FlightRepository flights, DcsService dcs) {
        this.gateway = gateway;
        this.cases = cases;
        this.flights = flights;
        this.dcs = dcs;
    }

    @EventListener
    @Order(NotificationListener.ORDER)
    public void on(FlightDelayUpdated e) {
        String commentPart = (e.comment() != null && !e.comment().isBlank()) ? " (" + e.comment() + ")" : "";
        String msg = "Рейс " + e.flightNumber() + " задержан на " + e.delayMinutes()
                + " мин" + commentPart + ". Проверьте положенные услуги в SkyCare.";

        Set<String> phones = resolveFlightPhones(e.flightId(), e.flightNumber());
        if (phones.isEmpty()) {
            gateway.send("sms", "flight:" + e.flightNumber(), msg, e.flightNumber(), null);
            return;
        }
        int sent = 0;
        for (String phone : phones) {
            if (sent >= MAX_DELAY_RECIPIENTS) break;
            gateway.send("sms", phone, msg, e.flightNumber(), null);
            sent++;
        }
    }

    @EventListener
    @Order(NotificationListener.ORDER)
    public void on(ServiceIssued e) {
        String msg = "Оформлена услуга (" + e.ctx().serviceType().value() + "): "
                + e.providerName() + ", код " + e.reference() + ".";
        String phone = resolveCasePhone(e.ctx().caseId());
        String recipient = (phone != null && !phone.isBlank()) ? phone : "case:" + e.ctx().caseId();
        String channel = (phone != null && !phone.isBlank()) ? "sms" : "push";
        gateway.send(channel, recipient, msg, e.ctx().flightNumber(), e.ctx().caseId());
    }

    private String resolveCasePhone(String caseId) {
        if (cases == null || caseId == null) return null;
        return cases.findById(caseId).map(Case::phone).orElse(null);
    }

    private Set<String> resolveFlightPhones(String flightId, String flightNumber) {
        Set<String> phones = new LinkedHashSet<>();
        if (flights == null || dcs == null || flightId == null) {
            return phones;
        }
        Flight flight = flights.findById(flightId).orElse(null);
        if (flight == null) {
            return phones;
        }
        List<DcsPassenger> manifest = dcs.manifest(flightNumber, flight.flightDate());
        for (DcsPassenger p : manifest) {
            if (p.phone() != null && !p.phone().isBlank()) {
                phones.add(p.phone().trim());
            }
        }
        return phones;
    }
}
