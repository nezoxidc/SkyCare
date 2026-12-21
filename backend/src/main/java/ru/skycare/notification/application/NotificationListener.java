package ru.skycare.notification.application;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
 * Подписчик доменных событий для отправки уведомлений во внешний SMS/push-шлюз и бот-каналы.
 * Номер телефона пассажира берётся напрямую из посадочного талона (BCBP / DCS),
 * а метаданные (flight_id, flight_number, case_id, phone, event_type, delay_minutes)
 * позволяют Telegram-боту мгновенно доставлять обновления подписчикам.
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

        Flight flight = resolveFlight(e.flightId());
        LocalDate flightDate = flight != null ? flight.flightDate() : null;
        Map<String, String> phoneToCaseId = resolveCaseIdsByPhone(e.flightId());
        Set<String> phones = resolveFlightPhones(flight, e.flightNumber(), phoneToCaseId);

        if (phones.isEmpty()) {
            Map<String, Object> meta = baseDelayMetadata(e, flightDate, null, null);
            gateway.sendRich("sms", "flight:" + e.flightNumber(), msg, e.flightNumber(), null, meta);
            return;
        }
        int sent = 0;
        for (String phone : phones) {
            if (sent >= MAX_DELAY_RECIPIENTS) break;
            String caseId = phoneToCaseId.get(phone);
            Map<String, Object> meta = baseDelayMetadata(e, flightDate, caseId, phone);
            gateway.sendRich("sms", phone, msg, e.flightNumber(), caseId, meta);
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
        Flight flight = resolveFlight(e.ctx().flightId());

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("event_type", "service_issued");
        if (e.ctx().flightId() != null && !e.ctx().flightId().isBlank()) {
            meta.put("flight_id", e.ctx().flightId());
        }
        if (e.ctx().flightNumber() != null && !e.ctx().flightNumber().isBlank()) {
            meta.put("flight_number", e.ctx().flightNumber());
        }
        if (flight != null && flight.flightDate() != null) {
            meta.put("flight_date", flight.flightDate().toString());
        }
        if (e.ctx().caseId() != null && !e.ctx().caseId().isBlank()) {
            meta.put("case_id", e.ctx().caseId());
        }
        meta.put("service_type", e.ctx().serviceType().value());
        if (phone != null && !phone.isBlank()) {
            meta.put("phone", phone.trim());
        }
        gateway.sendRich(channel, recipient, msg, e.ctx().flightNumber(), e.ctx().caseId(), meta);
    }

    private static Map<String, Object> baseDelayMetadata(FlightDelayUpdated e, LocalDate flightDate,
                                                         String caseId, String phone) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("event_type", "flight_delay");
        if (e.flightId() != null && !e.flightId().isBlank()) {
            meta.put("flight_id", e.flightId());
        }
        if (e.flightNumber() != null && !e.flightNumber().isBlank()) {
            meta.put("flight_number", e.flightNumber());
        }
        if (flightDate != null) {
            meta.put("flight_date", flightDate.toString());
        }
        meta.put("delay_minutes", e.delayMinutes());
        if (caseId != null && !caseId.isBlank()) {
            meta.put("case_id", caseId);
        }
        if (phone != null && !phone.isBlank()) {
            meta.put("phone", phone.trim());
        }
        return meta;
    }

    private Flight resolveFlight(String flightId) {
        if (flights == null || flightId == null) return null;
        return flights.findById(flightId).orElse(null);
    }

    private String resolveCasePhone(String caseId) {
        if (cases == null || caseId == null) return null;
        return cases.findById(caseId).map(Case::phone).orElse(null);
    }

    private Map<String, String> resolveCaseIdsByPhone(String flightId) {
        Map<String, String> map = new LinkedHashMap<>();
        if (cases == null || flightId == null) {
            return map;
        }
        for (Case c : cases.findByFlightId(flightId)) {
            if (c.phone() != null && !c.phone().isBlank()) {
                map.putIfAbsent(c.phone().trim(), c.id());
            }
        }
        return map;
    }

    private Set<String> resolveFlightPhones(Flight flight, String flightNumber, Map<String, String> phoneToCaseId) {
        Set<String> phones = new LinkedHashSet<>();
        if (flight != null && dcs != null) {
            List<DcsPassenger> manifest = dcs.manifest(flightNumber, flight.flightDate());
            for (DcsPassenger p : manifest) {
                if (p.phone() != null && !p.phone().isBlank()) {
                    phones.add(p.phone().trim());
                }
            }
        }
        phones.addAll(phoneToCaseId.keySet());
        return phones;
    }
}
