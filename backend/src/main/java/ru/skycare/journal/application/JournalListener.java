package ru.skycare.journal.application;

import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.CaseEvents.CaseCreated;
import ru.skycare.caseflow.domain.ServiceOrderEvents.Ctx;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceCancelled;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceCompleted;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceIssued;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceManualRequired;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceRedeemed;
import ru.skycare.caseflow.domain.ServiceOrderEvents.VerifyPerformed;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.FlightEvents.FlightDelayUpdated;
import ru.skycare.flight.domain.FlightEvents.FlightUploaded;
import ru.skycare.flight.domain.FlightEvents.FlightsImported;
import ru.skycare.journal.domain.JournalEvent;
import ru.skycare.partner.hotel.domain.HotelEvents.QuotaUpdated;

/**
 * Превращает доменные события в записи журнала. Бизнес-код журнал не вызывает —
 * он только публикует события; добавить SMS/push можно такими же подписчиками.
 */
@Service
public class JournalListener {
    /** Журнал пишется раньше реакций на событие. Spring берёт порядок с метода, а не с класса. */
    public static final int ORDER = 10;

    private final JournalService journal;

    public JournalListener(JournalService journal) {
        this.journal = journal;
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(CaseCreated e) {
        journal.record(new JournalDraft(JournalEvent.CASE_CREATED, e.caseId(), null, null, e.flightId(),
                e.flightNumber(), "system", e.surname() + " " + e.pnr()));
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(ServiceIssued e) {
        record(JournalEvent.SERVICE_ISSUED, e.ctx(), e.actor(), e.providerName() + " " + e.reference());
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(ServiceManualRequired e) {
        record(JournalEvent.SERVICE_MANUAL_REQUIRED, e.ctx(), e.actor(), e.note());
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(ServiceRedeemed e) {
        record(JournalEvent.SERVICE_REDEEMED, e.ctx(), e.actor(), e.checkpoint() == null ? "" : e.checkpoint());
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(ServiceCompleted e) {
        record(JournalEvent.SERVICE_COMPLETED, e.ctx(), e.actor(), "");
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(ServiceCancelled e) {
        record(JournalEvent.SERVICE_CANCELLED, e.ctx(), e.actor(), e.reason().name());
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(VerifyPerformed e) {
        record(e.allowed() ? JournalEvent.VERIFY_ALLOW : JournalEvent.VERIFY_DENY, e.ctx(), e.actor(),
                e.reason().name() + (e.checkpoint() != null ? " @ " + e.checkpoint() : ""));
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(FlightDelayUpdated e) {
        journal.record(new JournalDraft(JournalEvent.FLIGHT_DELAY_UPDATED, null, null, null, e.flightId(),
                e.flightNumber(), e.actor(), "Задержка " + e.delayMinutes() + " мин (" + e.source().value() + ")"
                + (e.comment() != null ? ": " + e.comment() : "")));
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(FlightUploaded e) {
        journal.record(new JournalDraft(JournalEvent.FLIGHT_UPLOADED, null, null, null, e.flightId(),
                e.flightNumber(), e.actor(), "Сотрудник авиакомпании загрузил рейс " + e.flightNumber() + " (" + e.route() + ")"));
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(FlightsImported e) {
        journal.record(new JournalDraft(JournalEvent.FLIGHT_UPLOADED, null, null, null, null,
                null, e.actor(), "Сотрудник авиакомпании загрузил расписание: " + e.count() + " рейсов"));
    }

    @EventListener
    @Order(JournalListener.ORDER)
    public void on(QuotaUpdated e) {
        journal.record(new JournalDraft(JournalEvent.QUOTA_UPDATED, null, null, ServiceType.HOTEL, null, null,
                e.actor(), e.hotelId() + " " + e.date() + " total=" + e.total()));
    }

    private void record(JournalEvent event, Ctx ctx, String actor, String details) {
        journal.record(new JournalDraft(event, ctx.caseId(), ctx.serviceId(), ctx.serviceType(), ctx.flightId(),
                ctx.flightNumber(), actor, details));
    }
}
