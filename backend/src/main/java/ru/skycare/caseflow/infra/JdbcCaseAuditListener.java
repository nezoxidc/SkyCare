package ru.skycare.caseflow.infra;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.caseflow.domain.CaseEvents.CaseCreated;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceCancelled;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceCompleted;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceIssued;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceRedeemed;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.partner.client.application.PartnerEmulatorClient;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteHotel;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteTransfer;

/**
 * Синхронизирует события сканирования и выдачи/изменения услуг с 9-табличной схемой PostgreSQL:
 * - CaseCreated -> data.passes.scanned_at = CURRENT_TIMESTAMP
 * - ServiceIssued (HOTEL) -> INSERT INTO dictionaries.hotels (pass_id, ..., hotel_status='booked')
 * - ServiceIssued (TRANSFER) -> INSERT INTO data.transfers (pass_id, ..., transfer_status='assigned')
 * - ServiceIssued (BAGGAGE) -> INSERT INTO data.baggage (pass_id, ..., storage_status='stored')
 * - ServiceRedeemed / ServiceCompleted / ServiceCancelled -> обновляет статусы соответствующих актов.
 */
public class JdbcCaseAuditListener {
    private static final Logger log = LoggerFactory.getLogger(JdbcCaseAuditListener.class);
    public static final int ORDER = 15;
    private static final Pattern IATA_PATTERN = Pattern.compile("^[A-Z]{3}$");
    private static final Set<String> VALID_TRANSFER_STATUSES = Set.of(
            "scheduled", "boarding", "departed", "completed", "cancelled");

    private record PassRef(long passId, long flightId, LocalDate flightDate,
                           String airportIata, String airportName, String airportCity) {}

    private record ServiceRef(long passId, ServiceType type, long rowId) {}

    private final JdbcTemplate jdbc;
    private final ServiceOrderRepository orders;
    private final PartnerEmulatorClient partnerClient;
    private final Map<String, PassRef> casePasses = new ConcurrentHashMap<>();
    private final Map<String, ServiceRef> serviceRefs = new ConcurrentHashMap<>();

    public JdbcCaseAuditListener(JdbcTemplate jdbc) {
        this(jdbc, null, PartnerEmulatorClient.disabled());
    }

    public JdbcCaseAuditListener(JdbcTemplate jdbc, ServiceOrderRepository orders, PartnerEmulatorClient partnerClient) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.partnerClient = partnerClient == null ? PartnerEmulatorClient.disabled() : partnerClient;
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
                           TRIM(dep.iata_code) AS airport_iata,
                           dep.name AS airport_name,
                           dep.city AS airport_city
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
                            rs.getString("airport_iata"),
                            rs.getString("airport_name"),
                            rs.getString("airport_city")),
                    dbFlightId, norm(e.pnr()), norm(e.surname()));

            if (rows.isEmpty()) {
                rows = jdbc.query(
                        """
                        SELECT p.id, p.flight_id,
                               (f.scheduled_departure AT TIME ZONE 'UTC')::date AS flight_date,
                               TRIM(dep.iata_code) AS airport_iata,
                               dep.name AS airport_name,
                               dep.city AS airport_city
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
                                rs.getString("airport_iata"),
                                rs.getString("airport_name"),
                                rs.getString("airport_city")),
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

            Optional<ServiceOrder> orderOpt = orders == null
                    ? Optional.empty()
                    : orders.findById(e.ctx().serviceId());

            ServiceType type = e.ctx().serviceType();
            if (type == ServiceType.HOTEL) {
                long hotelRowId = insertHotelAct(ref, e, orderOpt);
                serviceRefs.put(e.ctx().serviceId(), new ServiceRef(ref.passId(), ServiceType.HOTEL, hotelRowId));
            } else if (type == ServiceType.TRANSFER) {
                long transferRowId = insertTransferAct(ref, e, orderOpt);
                serviceRefs.put(e.ctx().serviceId(), new ServiceRef(ref.passId(), ServiceType.TRANSFER, transferRowId));
            } else if (type == ServiceType.BAGGAGE) {
                long baggageRowId = insertBaggageAct(ref, e);
                serviceRefs.put(e.ctx().serviceId(), new ServiceRef(ref.passId(), ServiceType.BAGGAGE, baggageRowId));
            }
        } catch (Exception ex) {
            log.warn("Could not persist issued service {}: {}", e.ctx().serviceId(), ex.getMessage());
        }
    }

    private long insertHotelAct(PassRef ref, ServiceIssued e, Optional<ServiceOrder> orderOpt) {
        String hotelName = truncate(nonBlank(e.providerName(), "Отель-партнёр"), 200);
        RemoteHotel matched = findRemoteHotel(hotelName);

        String fallbackCity = nonBlank(ref.airportCity(), "Москва");
        String orderAddr = orderOpt.map(ServiceOrder::providerAddress).orElse(null);
        String defaultAddr = fallbackCity + ", аэропорт " + nonBlank(ref.airportIata(), "—");

        String address = truncate(nonBlank(matched != null ? matched.address() : null,
                nonBlank(orderAddr, defaultAddr)), 300);
        String city = truncate(nonBlank(matched != null ? matched.city() : null, fallbackCity), 120);
        String iata = validIataOrNull(matched != null ? matched.airportIata() : ref.airportIata());
        if (iata == null) iata = validIataOrNull(ref.airportIata());
        int totalRooms = matched != null && matched.totalRooms() > 0 ? matched.totalRooms() : 50;
        String phone = truncateOrNull(matched != null ? matched.contactPhone() : null, 40);
        String email = truncateOrNull(matched != null ? matched.contactEmail() : null, 160);
        String partner = truncateOrNull(nonBlank(matched != null ? matched.partnerName() : null, hotelName), 200);

        Long id = jdbc.queryForObject(
                """
                INSERT INTO dictionaries.hotels
                  (pass_id, name, address, city, airport_iata, total_rooms,
                   contact_phone, contact_email, partner_name,
                   hotel_check_in, hotel_check_out, hotel_status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'booked')
                RETURNING id
                """,
                Long.class,
                ref.passId(),
                hotelName,
                address,
                city,
                iata,
                totalRooms,
                phone,
                email,
                partner,
                Date.valueOf(ref.flightDate()),
                Date.valueOf(ref.flightDate().plusDays(1)));
        return id == null ? 0L : id;
    }

    private long insertTransferAct(PassRef ref, ServiceIssued e, Optional<ServiceOrder> orderOpt) {
        String vehicleHint = extractHint(e.providerName(), "Шаттл ");
        RemoteTransfer matched = findRemoteTransfer(vehicleHint);

        String iata = validIataOrNull(matched != null ? matched.airportIata() : ref.airportIata());
        if (iata == null) iata = validIataOrNull(ref.airportIata());
        String direction = matched != null && "to_airport".equalsIgnoreCase(nonBlank(matched.direction(), "to_hotel"))
                ? "to_airport" : "to_hotel";

        String orderRoute = orderOpt.map(ServiceOrder::providerAddress).orElse("");
        String[] routeParts = splitRoute(orderRoute);
        String fallbackDep = "Аэропорт " + nonBlank(ref.airportName(), nonBlank(ref.airportIata(), "—"));
        String depLoc = truncate(nonBlank(matched != null ? matched.departureLocation() : null,
                nonBlank(routeParts[0], fallbackDep)), 200);
        String arrLoc = truncate(nonBlank(matched != null ? matched.arrivalLocation() : null,
                nonBlank(routeParts[1], "Отель-партнёр")), 200);
        Timestamp depTime = parseTimestamp(matched != null ? matched.departureTime() : null);
        String vehicle = truncateOrNull(nonBlank(matched != null ? matched.vehicleNumber() : null, vehicleHint), 32);
        int capacity = matched != null && matched.capacity() > 0 ? matched.capacity() : 18;
        String status = normalizeTransferStatus(matched != null ? matched.status() : null);

        Long id = jdbc.queryForObject(
                """
                INSERT INTO data.transfers
                  (pass_id, airport_iata, direction, departure_location, arrival_location,
                   departure_time, vehicle_number, capacity, status, transfer_status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'assigned')
                RETURNING id
                """,
                Long.class,
                ref.passId(),
                iata,
                direction,
                depLoc,
                arrLoc,
                depTime,
                vehicle,
                capacity,
                status);
        return id == null ? 0L : id;
    }

    private long insertBaggageAct(PassRef ref, ServiceIssued e) {
        String rawTag = "BG-" + ref.passId() + "-" + nonBlank(e.reference(), e.ctx().serviceId());
        String tag = truncate(rawTag, 64);
        Long id = jdbc.queryForObject(
                """
                INSERT INTO data.baggage
                  (pass_id, tag_number, weight_kg, baggage_type, status, checked_in_at, storage_status)
                VALUES (?, ?, 18.00, 'checked', 'registered', CURRENT_TIMESTAMP, 'stored')
                ON CONFLICT (tag_number) DO UPDATE SET
                  checked_in_at = CURRENT_TIMESTAMP,
                  checked_out_at = NULL,
                  storage_status = 'stored'
                RETURNING id
                """,
                Long.class,
                ref.passId(), tag);
        return id == null ? 0L : id;
    }

    private RemoteHotel findRemoteHotel(String hotelName) {
        if (!partnerClient.isEnabled() || hotelName == null || hotelName.isBlank()) return null;
        try {
            return partnerClient.fetchHotels()
                    .flatMap(cat -> cat.hotels().stream()
                            .filter(h -> h.name() != null && h.name().trim().equalsIgnoreCase(hotelName.trim()))
                            .findFirst())
                    .orElse(null);
        } catch (Exception ignored) {
            return null;
        }
    }

    private RemoteTransfer findRemoteTransfer(String vehicleHint) {
        if (!partnerClient.isEnabled() || vehicleHint == null || vehicleHint.isBlank()) return null;
        try {
            return partnerClient.fetchTransfers()
                    .flatMap(cat -> cat.transfers().stream()
                            .filter(t -> t.vehicleNumber() != null
                                    && (t.vehicleNumber().trim().equalsIgnoreCase(vehicleHint.trim())
                                    || vehicleHint.toUpperCase(Locale.ROOT).contains(t.vehicleNumber().trim().toUpperCase(Locale.ROOT))))
                            .findFirst())
                    .orElse(null);
        } catch (Exception ignored) {
            return null;
        }
    }

    @EventListener
    @Order(ORDER)
    public void on(ServiceRedeemed e) {
        if (jdbc == null) return;
        ServiceRef ref = serviceRefs.get(e.ctx().serviceId());
        if (ref == null || ref.rowId() <= 0) return;
        try {
            switch (ref.type()) {
                case HOTEL -> jdbc.update(
                        "UPDATE dictionaries.hotels SET hotel_status = 'checked_in' WHERE id = ?",
                        ref.rowId());
                case TRANSFER -> jdbc.update(
                        "UPDATE data.transfers SET transfer_status = 'boarded' WHERE id = ?",
                        ref.rowId());
                case BAGGAGE -> jdbc.update(
                        "UPDATE data.baggage SET status = 'offloaded', checked_in_at = COALESCE(checked_in_at, CURRENT_TIMESTAMP), storage_status = 'stored' WHERE id = ?",
                        ref.rowId());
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
        if (ref == null || ref.rowId() <= 0) return;
        try {
            switch (ref.type()) {
                case HOTEL -> jdbc.update(
                        "UPDATE dictionaries.hotels SET hotel_status = 'checked_out' WHERE id = ?",
                        ref.rowId());
                case TRANSFER -> jdbc.update(
                        "UPDATE data.transfers SET transfer_status = 'completed' WHERE id = ?",
                        ref.rowId());
                case BAGGAGE -> jdbc.update(
                        "UPDATE data.baggage SET status = 'claimed', checked_out_at = CURRENT_TIMESTAMP, storage_status = 'returned' WHERE id = ?",
                        ref.rowId());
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
        if (ref == null || ref.rowId() <= 0) return;
        try {
            switch (ref.type()) {
                case HOTEL -> jdbc.update(
                        "UPDATE dictionaries.hotels SET hotel_status = 'cancelled' WHERE id = ?",
                        ref.rowId());
                case TRANSFER -> jdbc.update(
                        "UPDATE data.transfers SET transfer_status = 'cancelled' WHERE id = ?",
                        ref.rowId());
                case BAGGAGE -> jdbc.update(
                        "UPDATE data.baggage SET checked_out_at = CURRENT_TIMESTAMP, storage_status = 'returned' WHERE id = ?",
                        ref.rowId());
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
        return "";
    }

    private static String[] splitRoute(String route) {
        if (route == null || route.isBlank()) return new String[]{"", ""};
        String[] parts = route.split("→|->|—", 2);
        if (parts.length == 2) {
            return new String[]{parts[0].trim(), parts[1].trim()};
        }
        return new String[]{route.trim(), ""};
    }

    private static Timestamp parseTimestamp(String raw) {
        if (raw != null && !raw.isBlank()) {
            String s = raw.trim();
            try {
                return Timestamp.from(OffsetDateTime.parse(s).toInstant());
            } catch (Exception ignored) { }
            try {
                return Timestamp.from(Instant.parse(s));
            } catch (Exception ignored) { }
            try {
                LocalDateTime ldt = LocalDateTime.parse(s.replace(' ', 'T'));
                return Timestamp.from(ldt.toInstant(ZoneOffset.UTC));
            } catch (Exception ignored) { }
            try {
                LocalDateTime ldt = LocalDateTime.parse(s, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
                return Timestamp.from(ldt.toInstant(ZoneOffset.UTC));
            } catch (Exception ignored) { }
            try {
                LocalTime lt = LocalTime.parse(s);
                return Timestamp.from(LocalDate.now(ZoneOffset.UTC).atTime(lt).toInstant(ZoneOffset.UTC));
            } catch (Exception ignored) { }
        }
        return Timestamp.from(Instant.now().plusSeconds(1800));
    }

    private static String normalizeTransferStatus(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return VALID_TRANSFER_STATUSES.contains(s) ? s : "scheduled";
    }

    private static String validIataOrNull(String raw) {
        if (raw == null) return null;
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return IATA_PATTERN.matcher(up).matches() ? up : null;
    }

    private static String nonBlank(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private static String truncateOrNull(String s, int maxLen) {
        if (s == null || s.isBlank()) return null;
        String trimmed = s.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
