package ru.skycare.dcs.infra;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.common.time.MoscowTime;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.domain.IngestStats;
import ru.skycare.dcs.domain.StoredCheckIn;
import ru.skycare.dcs.domain.StoredCheckInPage;

/**
 * Реализация хранилища DCS-данных поверх 9-табличной схемы PostgreSQL (data.passes, data.flights).
 * При приёме события регистрации из DCS поле scanned_at остаётся NULL (заполняется при скане пассажиром).
 */
public class JdbcIngestRepository implements IngestRepository {
    private final JdbcTemplate jdbc;
    private final AtomicReference<LocalDateTime> lastIngestedAt = new AtomicReference<>();
    private final Map<String, Long> eventIdToPassId = new ConcurrentHashMap<>();
    private final Map<Long, String> passIdToEventId = new ConcurrentHashMap<>();

    public JdbcIngestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Long> findFlightId(String flightNumber, LocalDate flightDate) {
        List<Long> ids = jdbc.query(
                "SELECT id FROM data.flights WHERE UPPER(flight_number) = ? AND (scheduled_departure AT TIME ZONE 'Europe/Moscow')::date = ? ORDER BY id LIMIT 1",
                (rs, rowNum) -> rs.getLong("id"),
                norm(flightNumber), Date.valueOf(flightDate));
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    @Override
    public Optional<StoredCheckIn> insertCheckInIfAbsent(long flightId, IngestCheckIn c) {
        String eventId = c.eventId() == null ? "" : c.eventId().trim();
        if (!eventId.isEmpty() && eventIdToPassId.containsKey(eventId)) {
            return Optional.empty();
        }

        IngestPassenger p = c.passenger();
        String fullName = buildFullName(p);
        String phone = (p != null && p.phone() != null && !p.phone().isBlank())
                ? p.phone().trim()
                : null;
        String barcode = (c.barcode() != null && !c.barcode().isBlank())
                ? c.barcode().trim()
                : null;

        String sql = """
                INSERT INTO data.passes
                  (flight_id, pnr, full_name, phone, seat_number, barcode, scanned_at)
                VALUES (?, ?, ?, ?, ?, ?, NULL)
                ON CONFLICT DO NOTHING
                RETURNING id
                """;
        List<Long> ids = jdbc.query(sql,
                (rs, rowNum) -> rs.getLong("id"),
                flightId,
                norm(c.pnr()),
                fullName,
                phone,
                norm(c.seat()),
                barcode);
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        long passId = ids.get(0);
        if (!eventId.isEmpty()) {
            eventIdToPassId.put(eventId, passId);
            passIdToEventId.put(passId, eventId);
        }
        LocalDateTime now = MoscowTime.now();
        lastIngestedAt.set(now);
        return findStoredById(passId, c, now);
    }

    @Override
    public Optional<DcsPassenger> findCheckedInPassenger(String flightNumber, LocalDate flightDate,
                                                         String surname, String pnr) {
        String sql = """
                SELECT f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date AS flight_date,
                       SPLIT_PART(p.full_name, ' ', 1) AS surname,
                       LTRIM(SUBSTRING(p.full_name FROM LENGTH(SPLIT_PART(p.full_name, ' ', 1)) + 1)) AS given_name,
                       p.pnr,
                       COALESCE(p.seat_number, '') AS seat,
                       p.phone
                FROM data.passes p
                JOIN data.flights f ON f.id = p.flight_id
                WHERE UPPER(f.flight_number) = ?
                  AND (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date = ?
                  AND UPPER(SPLIT_PART(p.full_name, ' ', 1)) = ?
                  AND UPPER(p.pnr) = ?
                LIMIT 1
                """;
        List<DcsPassenger> rows = jdbc.query(sql, JdbcIngestRepository::mapDcsPassenger,
                norm(flightNumber), Date.valueOf(flightDate), norm(surname), norm(pnr));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<DcsPassenger> findCheckedInPassengerByBooking(String normalizedPnr, String normalizedLastName) {
        if (normalizedPnr == null || normalizedPnr.isBlank()
                || normalizedLastName == null || normalizedLastName.isBlank()) {
            return Optional.empty();
        }
        String pnr = norm(normalizedPnr);
        String lastName = norm(normalizedLastName);
        String sql = """
                SELECT f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date AS flight_date,
                       SPLIT_PART(p.full_name, ' ', 1) AS surname,
                       LTRIM(SUBSTRING(p.full_name FROM LENGTH(SPLIT_PART(p.full_name, ' ', 1)) + 1)) AS given_name,
                       p.pnr,
                       COALESCE(p.seat_number, '') AS seat,
                       p.phone
                FROM data.passes p
                JOIN data.flights f ON f.id = p.flight_id
                WHERE UPPER(TRIM(p.pnr)) = ?
                  AND (
                        UPPER(SPLIT_PART(TRIM(p.full_name), ' ', 1)) = ?
                     OR UPPER(SPLIT_PART(TRIM(p.full_name), '/', 1)) = ?
                     OR UPPER(TRIM(p.full_name)) = ?
                  )
                ORDER BY (f.status = 'delayed') DESC, f.scheduled_departure DESC, p.id DESC
                LIMIT 1
                """;
        List<DcsPassenger> rows = jdbc.query(sql, JdbcIngestRepository::mapDcsPassenger,
                pnr, lastName, lastName, lastName);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<DcsPassenger> manifestForFlight(String flightNumber, LocalDate flightDate) {
        String sql = """
                SELECT f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date AS flight_date,
                       SPLIT_PART(p.full_name, ' ', 1) AS surname,
                       LTRIM(SUBSTRING(p.full_name FROM LENGTH(SPLIT_PART(p.full_name, ' ', 1)) + 1)) AS given_name,
                       p.pnr,
                       COALESCE(p.seat_number, '') AS seat,
                       p.phone
                FROM data.passes p
                JOIN data.flights f ON f.id = p.flight_id
                WHERE UPPER(f.flight_number) = ?
                  AND (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date = ?
                ORDER BY p.seat_number NULLS LAST, p.id
                LIMIT 500
                """;
        return jdbc.query(sql, JdbcIngestRepository::mapDcsPassenger, norm(flightNumber), Date.valueOf(flightDate));
    }

    @Override
    public List<StoredCheckIn> checkInsForFlight(String flightNumber, LocalDate flightDate) {
        String sql = """
                SELECT p.id,
                       p.flight_id,
                       f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date AS flight_date,
                       TRIM(dep.iata_code) AS origin,
                       TRIM(arr.iata_code) AS destination,
                       SPLIT_PART(p.full_name, ' ', 1) AS surname,
                       LTRIM(SUBSTRING(p.full_name FROM LENGTH(SPLIT_PART(p.full_name, ' ', 1)) + 1)) AS given_name,
                       p.phone,
                       p.pnr,
                       COALESCE(p.seat_number, '') AS seat,
                       COALESCE(p.barcode, '') AS barcode,
                       (p.scanned_at AT TIME ZONE 'Europe/Moscow') AS scanned_msk,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow') AS sched_msk
                FROM data.passes p
                JOIN data.flights f ON f.id = p.flight_id
                JOIN dictionaries.airports dep ON dep.id = f.departure_airport_id
                JOIN dictionaries.airports arr ON arr.id = f.arrival_airport_id
                WHERE UPPER(f.flight_number) = ?
                  AND (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date = ?
                ORDER BY p.seat_number ASC NULLS LAST, p.id ASC
                LIMIT 500
                """;
        return jdbc.query(sql, (rs, n) -> mapStoredCheckIn(rs, null, null), norm(flightNumber), Date.valueOf(flightDate));
    }

    @Override
    public List<StoredCheckIn> latestCheckIns(int limit) {
        String sql = """
                SELECT p.id,
                       p.flight_id,
                       f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date AS flight_date,
                       TRIM(dep.iata_code) AS origin,
                       TRIM(arr.iata_code) AS destination,
                       SPLIT_PART(p.full_name, ' ', 1) AS surname,
                       LTRIM(SUBSTRING(p.full_name FROM LENGTH(SPLIT_PART(p.full_name, ' ', 1)) + 1)) AS given_name,
                       p.phone,
                       p.pnr,
                       COALESCE(p.seat_number, '') AS seat,
                       COALESCE(p.barcode, '') AS barcode,
                       (p.scanned_at AT TIME ZONE 'Europe/Moscow') AS scanned_msk,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow') AS sched_msk
                FROM data.passes p
                JOIN data.flights f ON f.id = p.flight_id
                JOIN dictionaries.airports dep ON dep.id = f.departure_airport_id
                JOIN dictionaries.airports arr ON arr.id = f.arrival_airport_id
                ORDER BY p.id DESC
                LIMIT ?
                """;
        return jdbc.query(sql, (rs, n) -> mapStoredCheckIn(rs, null, null), limit);
    }

    @Override
    public StoredCheckInPage searchCheckIns(String query, int offset, int limit) {
        int safeOffset = Math.max(0, offset);
        int safeLimit = Math.max(1, Math.min(limit, 500));
        boolean hasQuery = query != null && !query.isBlank();
        String where = "";
        List<Object> params = new ArrayList<>();
        if (hasQuery) {
            String pattern = "%" + escapeLike(norm(query)) + "%";
            where = """
                     WHERE (
                           UPPER(COALESCE(p.pnr, '')) LIKE ? ESCAPE '\\'
                        OR UPPER(COALESCE(p.full_name, '')) LIKE ? ESCAPE '\\'
                        OR UPPER(COALESCE(p.phone, '')) LIKE ? ESCAPE '\\'
                        OR UPPER(COALESCE(f.flight_number, '')) LIKE ? ESCAPE '\\'
                        OR UPPER(COALESCE(p.seat_number, '')) LIKE ? ESCAPE '\\'
                        OR (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date::text LIKE ? ESCAPE '\\'
                     )
                    """;
            for (int i = 0; i < 6; i++) {
                params.add(pattern);
            }
        }

        String countSql = "SELECT COUNT(*) FROM data.passes p JOIN data.flights f ON f.id = p.flight_id" + where;
        Long totalObj = params.isEmpty()
                ? jdbc.queryForObject(countSql, Long.class)
                : jdbc.queryForObject(countSql, Long.class, params.toArray());
        long total = totalObj == null ? 0L : totalObj;
        if (total == 0L || safeOffset >= total) {
            return new StoredCheckInPage(List.of(), total, false);
        }

        List<Object> dataParams = new ArrayList<>(params.size() + 2);
        dataParams.addAll(params);
        dataParams.add(safeLimit);
        dataParams.add(safeOffset);

        String dataSql = """
                SELECT p.id,
                       p.flight_id,
                       f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date AS flight_date,
                       TRIM(dep.iata_code) AS origin,
                       TRIM(arr.iata_code) AS destination,
                       SPLIT_PART(p.full_name, ' ', 1) AS surname,
                       LTRIM(SUBSTRING(p.full_name FROM LENGTH(SPLIT_PART(p.full_name, ' ', 1)) + 1)) AS given_name,
                       p.phone,
                       p.pnr,
                       COALESCE(p.seat_number, '') AS seat,
                       COALESCE(p.barcode, '') AS barcode,
                       (p.scanned_at AT TIME ZONE 'Europe/Moscow') AS scanned_msk,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow') AS sched_msk
                FROM data.passes p
                JOIN data.flights f ON f.id = p.flight_id
                JOIN dictionaries.airports dep ON dep.id = f.departure_airport_id
                JOIN dictionaries.airports arr ON arr.id = f.arrival_airport_id
                """ + where + """
                ORDER BY p.id DESC
                LIMIT ? OFFSET ?
                """;
        List<StoredCheckIn> items = jdbc.query(dataSql, (rs, n) -> mapStoredCheckIn(rs, null, null), dataParams.toArray());
        return new StoredCheckInPage(items, total, (long) safeOffset + items.size() < total);
    }

    @Override
    public IngestStats stats(long duplicatesRejected) {
        Long uniquePax = jdbc.queryForObject(
                "SELECT COUNT(DISTINCT (UPPER(pnr), UPPER(full_name))) FROM data.passes", Long.class);
        Long fl = jdbc.queryForObject("SELECT COUNT(*) FROM data.flights", Long.class);
        Long passes = jdbc.queryForObject("SELECT COUNT(*) FROM data.passes", Long.class);
        Timestamp lastScanned = jdbc.queryForObject(
                "SELECT MAX(scanned_at) AT TIME ZONE 'Europe/Moscow' FROM data.passes", Timestamp.class);
        LocalDateTime lastAt = lastIngestedAt.get();
        if (lastScanned != null) {
            LocalDateTime scannedLdt = lastScanned.toLocalDateTime();
            if (lastAt == null || scannedLdt.isAfter(lastAt)) {
                lastAt = scannedLdt;
            }
        }
        return new IngestStats(
                "postgresql",
                uniquePax == null ? 0 : uniquePax,
                fl == null ? 0 : fl,
                passes == null ? 0 : passes,
                duplicatesRejected,
                lastAt);
    }

    private Optional<StoredCheckIn> findStoredById(long id, IngestCheckIn source, LocalDateTime receivedAt) {
        String sql = """
                SELECT p.id,
                       p.flight_id,
                       f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date AS flight_date,
                       TRIM(dep.iata_code) AS origin,
                       TRIM(arr.iata_code) AS destination,
                       SPLIT_PART(p.full_name, ' ', 1) AS surname,
                       LTRIM(SUBSTRING(p.full_name FROM LENGTH(SPLIT_PART(p.full_name, ' ', 1)) + 1)) AS given_name,
                       p.phone,
                       p.pnr,
                       COALESCE(p.seat_number, '') AS seat,
                       COALESCE(p.barcode, '') AS barcode,
                       (p.scanned_at AT TIME ZONE 'Europe/Moscow') AS scanned_msk,
                       (f.scheduled_departure AT TIME ZONE 'Europe/Moscow') AS sched_msk
                FROM data.passes p
                JOIN data.flights f ON f.id = p.flight_id
                JOIN dictionaries.airports dep ON dep.id = f.departure_airport_id
                JOIN dictionaries.airports arr ON arr.id = f.arrival_airport_id
                WHERE p.id = ?
                """;
        List<StoredCheckIn> list = jdbc.query(sql, (rs, n) -> mapStoredCheckIn(rs, source, receivedAt), id);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private static DcsPassenger mapDcsPassenger(ResultSet rs, int rowNum) throws SQLException {
        return new DcsPassenger(
                rs.getString("flight_number"),
                rs.getDate("flight_date").toLocalDate(),
                rs.getString("surname"),
                rs.getString("given_name"),
                rs.getString("pnr"),
                rs.getString("seat"),
                true,
                DcsProvider.S7_DCS,
                rs.getString("phone"));
    }

    private StoredCheckIn mapStoredCheckIn(ResultSet rs, IngestCheckIn source, LocalDateTime receivedAt)
            throws SQLException {
        long passId = rs.getLong("id");
        String eventId = (source != null && source.eventId() != null && !source.eventId().isBlank())
                ? source.eventId().trim()
                : passIdToEventId.getOrDefault(passId, "PASS-" + passId);
        Timestamp scannedTs = rs.getTimestamp("scanned_msk");
        Timestamp schedTs = rs.getTimestamp("sched_msk");
        LocalDateTime fallbackTs = scannedTs != null
                ? scannedTs.toLocalDateTime()
                : (schedTs != null ? schedTs.toLocalDateTime() : MoscowTime.now());
        LocalDateTime checkedInAt = (source != null && source.checkedInAt() != null)
                ? source.checkedInAt()
                : (receivedAt != null ? receivedAt : fallbackTs);
        LocalDateTime recAt = receivedAt != null ? receivedAt : fallbackTs;
        IngestPassenger pax = source != null ? source.passenger() : null;
        return new StoredCheckIn(
                passId,
                eventId,
                rs.getLong("flight_id"),
                passId,
                rs.getString("flight_number"),
                rs.getDate("flight_date").toLocalDate(),
                rs.getString("origin"),
                rs.getString("destination"),
                rs.getString("surname"),
                rs.getString("given_name"),
                pax != null && pax.citizenship() != null ? norm(pax.citizenship()) : "",
                pax != null && pax.documentType() != null ? norm(pax.documentType()) : "",
                pax != null && pax.documentNumber() != null ? norm(pax.documentNumber()) : "",
                rs.getString("phone"),
                rs.getString("pnr"),
                rs.getString("seat"),
                source != null && source.compartment() != null ? norm(source.compartment()) : "Y",
                rs.getString("barcode"),
                source != null && source.provider() != null ? source.provider() : DcsProvider.S7_DCS,
                checkedInAt,
                recAt);
    }

    private static String buildFullName(IngestPassenger p) {
        String sur = norm(p.surname());
        String giv = norm(p.givenName());
        String pat = p.patronymic() == null || p.patronymic().isBlank() ? null : norm(p.patronymic());
        return pat == null ? (sur + " " + giv).trim() : (sur + " " + giv + " " + pat).trim();
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
