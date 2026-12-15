package ru.skycare.caseflow.infra;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.caseflow.domain.CaseEvents.CaseCreated;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceCancelled;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceCompleted;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceIssued;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceRedeemed;
import ru.skycare.entitlement.application.EntitlementService;
import ru.skycare.entitlement.domain.EntitlementAssessment;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

/**
 * Синхронизирует проверки прав (dictionaries.eligibility_checks) и выданные услуги
 * (dictionaries.provided_services, hotel_bookings, transfer_passengers) в PostgreSQL.
 * Активируется только при наличии JdbcTemplate; ошибки синхронизации не прерывают основной поток.
 */
public class JdbcCaseAuditListener {
    private static final Logger log = LoggerFactory.getLogger(JdbcCaseAuditListener.class);
    public static final int ORDER = 15;

    private record EligibilityRef(long checkId, long boardingPassId, long passengerId, LocalDate flightDate) {}

    private final JdbcTemplate jdbc;
    private final FlightRepository flights;
    private final EntitlementService entitlements;
    private final Map<String, EligibilityRef> caseChecks = new ConcurrentHashMap<>();
    private final Map<String, Long> providedServices = new ConcurrentHashMap<>();

    public JdbcCaseAuditListener(JdbcTemplate jdbc, FlightRepository flights, EntitlementService entitlements) {
        this.jdbc = jdbc;
        this.flights = flights;
        this.entitlements = entitlements;
    }

    @EventListener
    @Order(ORDER)
    public void on(CaseCreated e) {
        if (jdbc == null) return;
        try {
            Long dbFlightId = parseDbId(e.flightId());
            if (dbFlightId == null) return;

            List<long[]> bpRows = jdbc.query(
                    """
                    SELECT bp.id, bp.passenger_id
                    FROM dictionaries.boarding_passes bp
                    WHERE bp.flight_id = ? AND UPPER(COALESCE(bp.pnr, '')) = ?
                    ORDER BY bp.id DESC
                    LIMIT 1
                    """,
                    (rs, n) -> new long[]{rs.getLong("id"), rs.getLong("passenger_id")},
                    dbFlightId, norm(e.pnr()));
            if (bpRows.isEmpty()) return;

            long bpId = bpRows.get(0)[0];
            long passengerId = bpRows.get(0)[1];
            Flight flight = flights.findById(e.flightId()).orElse(null);
            int delayMinutes = flight == null ? 0 : flight.delayMinutes();
            LocalDate flightDate = flight == null ? LocalDate.now() : flight.flightDate();
            EntitlementAssessment assess = flight == null
                    ? null
                    : entitlements.assess(flight.scheduledDeparture(), delayMinutes);

            boolean eligHotel = assess != null && assess.of(ServiceType.HOTEL).entitled();
            boolean eligTransfer = assess != null && assess.of(ServiceType.TRANSFER).entitled();
            boolean eligBaggage = assess != null && assess.of(ServiceType.BAGGAGE).entitled();
            String rulesVersion = assess == null ? "fap82-p99-v1" : assess.rulesVersion();

            Long checkId = jdbc.queryForObject(
                    """
                    INSERT INTO dictionaries.eligibility_checks
                      (boarding_pass_id, flight_id, delay_minutes, rules_version,
                       eligible_hotel, eligible_transfer, eligible_baggage)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    RETURNING id
                    """,
                    Long.class,
                    bpId, dbFlightId, delayMinutes, rulesVersion, eligHotel, eligTransfer, eligBaggage);
            if (checkId != null) {
                caseChecks.put(e.caseId(), new EligibilityRef(checkId, bpId, passengerId, flightDate));
            }
        } catch (Exception ex) {
            log.warn("Could not persist eligibility check for case {}: {}", e.caseId(), ex.getMessage());
        }
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceIssued e) {
        if (jdbc == null) return;
        try {
            EligibilityRef ref = caseChecks.get(e.ctx().caseId());
            if (ref == null) return;

            Long srvId = jdbc.queryForObject(
                    """
                    INSERT INTO dictionaries.provided_services
                      (eligibility_check_id, service_type, status, voucher_code, provided_at)
                    VALUES (?, ?, 'planned', ?, CURRENT_TIMESTAMP)
                    RETURNING id
                    """,
                    Long.class,
                    ref.checkId(), e.ctx().serviceType().value(), e.reference());
            if (srvId == null) return;
            providedServices.put(e.ctx().serviceId(), srvId);

            if (e.ctx().serviceType() == ServiceType.HOTEL) {
                List<Long> hotelIds = jdbc.query("SELECT id FROM data.hotels ORDER BY id LIMIT 1",
                        (rs, n) -> rs.getLong("id"));
                if (!hotelIds.isEmpty()) {
                    jdbc.update(
                            """
                            INSERT INTO dictionaries.hotel_bookings
                              (hotel_id, passenger_id, provided_service_id, check_in_date, check_out_date, status)
                            VALUES (?, ?, ?, ?, ?, 'booked')
                            """,
                            hotelIds.get(0), ref.passengerId(), srvId,
                            Date.valueOf(ref.flightDate()), Date.valueOf(ref.flightDate().plusDays(1)));
                }
            } else if (e.ctx().serviceType() == ServiceType.TRANSFER) {
                List<Long> transferIds = jdbc.query("SELECT id FROM data.transfers ORDER BY id LIMIT 1",
                        (rs, n) -> rs.getLong("id"));
                if (!transferIds.isEmpty()) {
                    jdbc.update(
                            """
                            INSERT INTO dictionaries.transfer_passengers
                              (transfer_id, passenger_id, provided_service_id, status)
                            VALUES (?, ?, ?, 'assigned')
                            """,
                            transferIds.get(0), ref.passengerId(), srvId);
                }
            }
        } catch (Exception ex) {
            log.warn("Could not persist provided service {}: {}", e.ctx().serviceId(), ex.getMessage());
        }
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceRedeemed e) {
        updateStatus(e.ctx().serviceId(), "provided");
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceCompleted e) {
        updateStatus(e.ctx().serviceId(), "provided");
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceCancelled e) {
        if (jdbc == null) return;
        Long srvId = providedServices.get(e.ctx().serviceId());
        if (srvId == null) return;
        try {
            jdbc.update("UPDATE dictionaries.provided_services SET status = 'cancelled' WHERE id = ?", srvId);
            jdbc.update("UPDATE dictionaries.hotel_bookings SET status = 'cancelled' WHERE provided_service_id = ?", srvId);
            jdbc.update("UPDATE dictionaries.transfer_passengers SET status = 'cancelled' WHERE provided_service_id = ?", srvId);
        } catch (Exception ex) {
            log.warn("Could not cancel provided service {}: {}", e.ctx().serviceId(), ex.getMessage());
        }
    }

    private void updateStatus(String serviceId, String status) {
        if (jdbc == null) return;
        Long srvId = providedServices.get(serviceId);
        if (srvId == null) return;
        try {
            jdbc.update(
                    "UPDATE dictionaries.provided_services SET status = ?, provided_at = CURRENT_TIMESTAMP WHERE id = ?",
                    status, srvId);
        } catch (Exception ex) {
            log.warn("Could not update provided service {}: {}", serviceId, ex.getMessage());
        }
    }

    private static Long parseDbId(String id) {
        if (id == null) return null;
        String s = id.trim();
        if (s.startsWith("FL-")) s = s.substring(3);
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
