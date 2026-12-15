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
import ru.skycare.entitlement.domain.ServiceType;

/**
 * Синхронизирует события сканирования и выдачи/изменения услуг с новой 10-табличной схемой PostgreSQL:
 * - CaseCreated -> data.passes.scanned_at = CURRENT_TIMESTAMP
 * - ServiceIssued (HOTEL) -> data.passes (hotel_id, hotel_check_in, hotel_check_out, hotel_status='booked') из data.v_hotel_occupancy
 * - ServiceIssued (TRANSFER) -> data.passes (transfer_id, transfer_status='assigned') из data.v_transfer_occupancy
 * - ServiceIssued (BAGGAGE) -> data.baggage с доступной ячейкой из dictionaries.cells (триггер trg_baggage_sync_cell обновит ячейку)
 * - ServiceRedeemed / ServiceCompleted / ServiceCancelled -> обновляет статусы в data.passes / data.baggage.
 */
public class JdbcCaseAuditListener {
    private static final Logger log = LoggerFactory.getLogger(JdbcCaseAuditListener.class);
    public static final int ORDER = 15;

    private record PassRef(long passId, long flightId, LocalDate flightDate, String airportIata) {}

    private record ServiceRef(long passId, ServiceType type, Long baggageId) {}

    private final JdbcTemplate jdbc;
    private final Map<String, PassRef> casePasses = new ConcurrentHashMap<>();
    private final Map<String, ServiceRef> serviceRefs = new ConcurrentHashMap<>();

    public JdbcCaseAuditListener(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @EventListener
    @Order(ORDER)
    public void on(CaseCreated e) {
        if (jdbc == null) return;
        try {
            Long dbFlightId = parseDbId(e.flightId());
            if (dbFlightId == null) return;

            List<PassRef> rows = jdbc.query(
                    """
                    SELECT p.id, p.flight_id,
                           (f.scheduled_departure AT TIME ZONE 'UTC')::date AS flight_date,
                           TRIM(dep.iata_code) AS airport_iata
                    FROM data.passes p
                    JOIN data.flights f ON f.id = p.flight_id
                    JOIN dictionaries.airports dep ON dep.id = f.departure_airport_id
                    WHERE p.flight_id = ?
                      AND UPPER(p.pnr) = ?
                      AND UPPER(SPLIT_PART(p.full_name, ' ', 1)) = ?
                    ORDER BY p.id DESC
                    LIMIT 1
                    """,
                    (rs, n) -> new PassRef(
                            rs.getLong("id"),
                            rs.getLong("flight_id"),
                            rs.getDate("flight_date").toLocalDate(),
                            rs.getString("airport_iata")),
                    dbFlightId, norm(e.pnr()), norm(e.surname()));

            if (rows.isEmpty()) {
                rows = jdbc.query(
                        """
                        SELECT p.id, p.flight_id,
                               (f.scheduled_departure AT TIME ZONE 'UTC')::date AS flight_date,
                               TRIM(dep.iata_code) AS airport_iata
                        FROM data.passes p
                        JOIN data.flights f ON f.id = p.flight_id
                        JOIN dictionaries.airports dep ON dep.id = f.departure_airport_id
                        WHERE p.flight_id = ? AND UPPER(p.pnr) = ?
                        ORDER BY p.id DESC
                        LIMIT 1
                        """,
                        (rs, n) -> new PassRef(
                                rs.getLong("id"),
                                rs.getLong("flight_id"),
                                rs.getDate("flight_date").toLocalDate(),
                                rs.getString("airport_iata")),
                        dbFlightId, norm(e.pnr()));
            }
            if (rows.isEmpty()) return;

            PassRef ref = rows.get(0);
            jdbc.update("UPDATE data.passes SET scanned_at = CURRENT_TIMESTAMP WHERE id = ?", ref.passId());
            casePasses.put(e.caseId(), ref);
        } catch (Exception ex) {
            log.warn("Could not persist pass scan for case {}: {}", e.caseId(), ex.getMessage());
        }
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceIssued e) {
        if (jdbc == null) return;
        try {
            PassRef ref = casePasses.get(e.ctx().caseId());
            if (ref == null) return;

            ServiceType type = e.ctx().serviceType();
            if (type == ServiceType.HOTEL) {
                List<Long> hotelIds = List.of();
                String hotelName = e.providerName() == null ? "" : e.providerName().trim();
                if (!hotelName.isEmpty()) {
                    hotelIds = jdbc.query(
                            """
                            SELECT id FROM dictionaries.hotels
                            WHERE LOWER(name) = LOWER(?)
                            ORDER BY id
                            LIMIT 1
                            """,
                            (rs, n) -> rs.getLong("id"),
                            hotelName);
                }
                if (hotelIds.isEmpty()) {
                    hotelIds = jdbc.query(
                            """
                            SELECT id FROM data.v_hotel_occupancy
                            WHERE free_rooms > 0
                            ORDER BY CASE WHEN airport_iata = ? THEN 0 ELSE 1 END, free_rooms DESC, id
                            LIMIT 1
                            """,
                            (rs, n) -> rs.getLong("id"),
                            ref.airportIata());
                }
                if (!hotelIds.isEmpty()) {
                    jdbc.update(
                            """
                            UPDATE data.passes
                               SET hotel_id = ?,
                                   hotel_check_in = ?,
                                   hotel_check_out = ?,
                                   hotel_status = 'booked'
                             WHERE id = ?
                            """,
                            hotelIds.get(0),
                            Date.valueOf(ref.flightDate()),
                            Date.valueOf(ref.flightDate().plusDays(1)),
                            ref.passId());
                    serviceRefs.put(e.ctx().serviceId(), new ServiceRef(ref.passId(), ServiceType.HOTEL, null));
                }
            } else if (type == ServiceType.TRANSFER) {
                List<Long> transferIds = List.of();
                String vehicleHint = extractHint(e.providerName(), "Шаттл ");
                if (!vehicleHint.isEmpty()) {
                    transferIds = jdbc.query(
                            """
                            SELECT id FROM data.transfers
                            WHERE vehicle_number IS NOT NULL
                              AND (UPPER(vehicle_number) = UPPER(?) OR UPPER(?) LIKE '%' || UPPER(vehicle_number) || '%')
                            ORDER BY CASE WHEN direction = 'to_hotel' THEN 0 ELSE 1 END,
                                     CASE WHEN status IN ('scheduled', 'boarding') THEN 0 ELSE 1 END,
                                     id
                            LIMIT 1
                            """,
                            (rs, n) -> rs.getLong("id"),
                            vehicleHint, vehicleHint);
                }
                if (transferIds.isEmpty()) {
                    transferIds = jdbc.query(
                            """
                            SELECT id FROM data.v_transfer_occupancy
                            WHERE free_seats > 0 AND status IN ('scheduled', 'boarding')
                            ORDER BY CASE WHEN airport_iata = ? THEN 0 ELSE 1 END,
                                     CASE WHEN direction = 'to_hotel' THEN 0 ELSE 1 END,
                                     departure_time ASC, id
                            LIMIT 1
                            """,
                            (rs, n) -> rs.getLong("id"),
                            ref.airportIata());
                }
                if (!transferIds.isEmpty()) {
                    jdbc.update(
                            """
                            UPDATE data.passes
                               SET transfer_id = ?,
                                   transfer_status = 'assigned'
                             WHERE id = ?
                            """,
                            transferIds.get(0),
                            ref.passId());
                    serviceRefs.put(e.ctx().serviceId(), new ServiceRef(ref.passId(), ServiceType.TRANSFER, null));
                }
            } else if (type == ServiceType.BAGGAGE) {
                List<Long> cellIds = List.of();
                String cellHint = extractHint(e.providerName(), "Ячейка ");
                if (!cellHint.isEmpty()) {
                    cellIds = jdbc.query(
                            """
                            SELECT c.id FROM dictionaries.cells c
                            WHERE UPPER(c.cell_number) = UPPER(?)
                              AND NOT EXISTS (
                                  SELECT 1 FROM data.baggage b
                                  WHERE b.cell_id = c.id AND b.storage_status = 'stored'
                              )
                            ORDER BY c.id
                            LIMIT 1
                            """,
                            (rs, n) -> rs.getLong("id"),
                            cellHint);
                }
                if (cellIds.isEmpty()) {
                    cellIds = jdbc.query(
                            """
                            SELECT c.id FROM dictionaries.cells c
                            WHERE c.status = 'available'
                              AND NOT EXISTS (
                                  SELECT 1 FROM data.baggage b
                                  WHERE b.cell_id = c.id AND b.storage_status = 'stored'
                              )
                            ORDER BY CASE WHEN c.airport_iata = ? THEN 0 ELSE 1 END, c.id
                            LIMIT 1
                            """,
                            (rs, n) -> rs.getLong("id"),
                            ref.airportIata());
                }
                if (!cellIds.isEmpty()) {
                    String rawTag = "BG-" + ref.passId() + "-" + e.reference();
                    String tag = rawTag.length() <= 64 ? rawTag : rawTag.substring(0, 64);
                    Long baggageId = jdbc.queryForObject(
                            """
                            INSERT INTO data.baggage
                              (pass_id, tag_number, weight_kg, baggage_type, status, cell_id, checked_in_at, storage_status)
                            VALUES (?, ?, 18.00, 'checked', 'registered', ?, CURRENT_TIMESTAMP, 'stored')
                            ON CONFLICT (tag_number) DO UPDATE SET
                              cell_id = EXCLUDED.cell_id,
                              checked_in_at = CURRENT_TIMESTAMP,
                              checked_out_at = NULL,
                              storage_status = 'stored'
                            RETURNING id
                            """,
                            Long.class,
                            ref.passId(), tag, cellIds.get(0));
                    serviceRefs.put(e.ctx().serviceId(), new ServiceRef(ref.passId(), ServiceType.BAGGAGE, baggageId));
                }
            }
        } catch (Exception ex) {
            log.warn("Could not persist issued service {}: {}", e.ctx().serviceId(), ex.getMessage());
        }
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceRedeemed e) {
        if (jdbc == null) return;
        ServiceRef ref = serviceRefs.get(e.ctx().serviceId());
        if (ref == null) return;
        try {
            switch (ref.type()) {
                case HOTEL -> jdbc.update(
                        "UPDATE data.passes SET hotel_status = 'checked_in' WHERE id = ? AND hotel_id IS NOT NULL",
                        ref.passId());
                case TRANSFER -> jdbc.update(
                        "UPDATE data.passes SET transfer_status = 'boarded' WHERE id = ? AND transfer_id IS NOT NULL",
                        ref.passId());
                case BAGGAGE -> {
                    if (ref.baggageId() != null) {
                        jdbc.update(
                                "UPDATE data.baggage SET status = 'offloaded', checked_in_at = COALESCE(checked_in_at, CURRENT_TIMESTAMP), storage_status = 'stored' WHERE id = ?",
                                ref.baggageId());
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Could not update redeemed service {}: {}", e.ctx().serviceId(), ex.getMessage());
        }
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceCompleted e) {
        if (jdbc == null) return;
        ServiceRef ref = serviceRefs.get(e.ctx().serviceId());
        if (ref == null) return;
        try {
            switch (ref.type()) {
                case HOTEL -> jdbc.update(
                        "UPDATE data.passes SET hotel_status = 'checked_out' WHERE id = ? AND hotel_id IS NOT NULL",
                        ref.passId());
                case TRANSFER -> jdbc.update(
                        "UPDATE data.passes SET transfer_status = 'completed' WHERE id = ? AND transfer_id IS NOT NULL",
                        ref.passId());
                case BAGGAGE -> {
                    if (ref.baggageId() != null) {
                        jdbc.update(
                                "UPDATE data.baggage SET status = 'claimed', checked_out_at = CURRENT_TIMESTAMP, storage_status = 'returned' WHERE id = ?",
                                ref.baggageId());
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Could not update completed service {}: {}", e.ctx().serviceId(), ex.getMessage());
        }
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceCancelled e) {
        if (jdbc == null) return;
        ServiceRef ref = serviceRefs.get(e.ctx().serviceId());
        if (ref == null) return;
        try {
            switch (ref.type()) {
                case HOTEL -> jdbc.update(
                        "UPDATE data.passes SET hotel_status = 'cancelled' WHERE id = ? AND hotel_id IS NOT NULL",
                        ref.passId());
                case TRANSFER -> jdbc.update(
                        "UPDATE data.passes SET transfer_status = 'cancelled' WHERE id = ? AND transfer_id IS NOT NULL",
                        ref.passId());
                case BAGGAGE -> {
                    if (ref.baggageId() != null) {
                        jdbc.update(
                                "UPDATE data.baggage SET checked_out_at = CURRENT_TIMESTAMP, storage_status = 'returned' WHERE id = ?",
                                ref.baggageId());
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Could not cancel service {}: {}", e.ctx().serviceId(), ex.getMessage());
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

    private static String extractHint(String providerName, String prefix) {
        if (providerName == null || providerName.isBlank()) return "";
        String trimmed = providerName.trim();
        if (prefix != null && trimmed.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))) {
            return trimmed.substring(prefix.length()).trim();
        }
        return trimmed;
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
