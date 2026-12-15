package ru.skycare.dcs.infra;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.domain.IngestStats;
import ru.skycare.dcs.domain.StoredCheckIn;

/**
 * Реализация хранилища DCS-данных поверх PostgreSQL-схемы SkyCare (data.passengers, dictionaries.boarding_passes).
 * Рейсы читаются из data.flights (загружаются исключительно сотрудником авиакомпании через JdbcFlightRepository).
 */
public class JdbcIngestRepository implements IngestRepository {
    private final JdbcTemplate jdbc;

    public JdbcIngestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long upsertPassenger(IngestPassenger p) {
        String sur = norm(p.surname());
        String giv = norm(p.givenName());
        String pat = p.patronymic() == null || p.patronymic().isBlank() ? null : norm(p.patronymic());
        String fullName = pat == null ? (sur + " " + giv).trim() : (sur + " " + giv + " " + pat).trim();

        String sql = """
                INSERT INTO data.passengers
                  (full_name, external_id, surname, given_name, patronymic, birth_date, gender,
                   citizenship, document_type, document_number, phone, email)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (document_type, document_number)
                WHERE document_type IS NOT NULL AND document_number IS NOT NULL
                DO UPDATE SET
                  full_name = EXCLUDED.full_name,
                  surname = EXCLUDED.surname,
                  given_name = EXCLUDED.given_name,
                  patronymic = COALESCE(EXCLUDED.patronymic, data.passengers.patronymic),
                  citizenship = EXCLUDED.citizenship,
                  phone = COALESCE(EXCLUDED.phone, data.passengers.phone),
                  email = COALESCE(EXCLUDED.email, data.passengers.email)
                RETURNING id
                """;
        Long id = jdbc.queryForObject(sql, Long.class,
                fullName,
                p.externalId(),
                sur,
                giv,
                pat,
                Date.valueOf(p.birthDate()),
                norm(p.gender()),
                norm(p.citizenship()),
                norm(p.documentType()),
                norm(p.documentNumber()),
                p.phone(),
                p.email());
        return id == null ? 0L : id;
    }

    @Override
    public Optional<Long> findFlightId(String flightNumber, LocalDate flightDate) {
        List<Long> ids = jdbc.query(
                "SELECT id FROM data.flights WHERE UPPER(flight_number) = ? AND (scheduled_departure AT TIME ZONE 'UTC')::date = ? ORDER BY id LIMIT 1",
                (rs, rowNum) -> rs.getLong("id"),
                norm(flightNumber), Date.valueOf(flightDate));
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    @Override
    public Optional<StoredCheckIn> insertCheckInIfAbsent(long flightId, long passengerId, IngestCheckIn c) {
        OffsetDateTime checkedAt = toUtc(c.checkedInAt() == null ? LocalDateTime.now() : c.checkedInAt());
        String phone = (c.passenger() != null && c.passenger().phone() != null && !c.passenger().phone().isBlank())
                ? c.passenger().phone().trim()
                : null;
        String sql = """
                INSERT INTO dictionaries.boarding_passes
                  (passenger_id, flight_id, seat_number, scanned_at,
                   event_id, pnr, compartment, sequence_number, barcode, passenger_phone, dcs_provider, checked_in, checked_in_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?, ?, ?, ?, ?, ?, ?, TRUE, ?)
                ON CONFLICT DO NOTHING
                RETURNING id
                """;
        List<Long> ids = jdbc.query(sql,
                (rs, rowNum) -> rs.getLong("id"),
                passengerId,
                flightId,
                norm(c.seat()),
                c.eventId(),
                norm(c.pnr()),
                c.compartment() == null ? "Y" : norm(c.compartment()),
                c.sequenceNumber() == null ? "0001" : c.sequenceNumber(),
                c.barcode(),
                phone,
                (c.provider() == null ? DcsProvider.S7_DCS : c.provider()).value(),
                checkedAt);
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        return findStoredById(ids.get(0));
    }

    @Override
    public Optional<DcsPassenger> findCheckedInPassenger(String flightNumber, LocalDate flightDate,
                                                         String surname, String pnr) {
        String sql = """
                SELECT f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'UTC')::date AS flight_date,
                       COALESCE(p.surname, p.full_name) AS surname,
                       COALESCE(p.given_name, '') AS given_name,
                       COALESCE(bp.pnr, '') AS pnr,
                       COALESCE(bp.seat_number, '') AS seat,
                       COALESCE(bp.checked_in, TRUE) AS checked_in,
                       COALESCE(bp.dcs_provider, 's7_dcs') AS dcs_provider,
                       COALESCE(bp.passenger_phone, p.phone) AS phone
                FROM dictionaries.boarding_passes bp
                JOIN data.flights f ON f.id = bp.flight_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                WHERE UPPER(f.flight_number) = ?
                  AND (f.scheduled_departure AT TIME ZONE 'UTC')::date = ?
                  AND UPPER(COALESCE(p.surname, p.full_name)) = ?
                  AND UPPER(COALESCE(bp.pnr, '')) = ?
                LIMIT 1
                """;
        List<DcsPassenger> rows = jdbc.query(sql, JdbcIngestRepository::mapDcsPassenger,
                norm(flightNumber), Date.valueOf(flightDate), norm(surname), norm(pnr));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<DcsPassenger> manifestForFlight(String flightNumber, LocalDate flightDate) {
        String sql = """
                SELECT f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'UTC')::date AS flight_date,
                       COALESCE(p.surname, p.full_name) AS surname,
                       COALESCE(p.given_name, '') AS given_name,
                       COALESCE(bp.pnr, '') AS pnr,
                       COALESCE(bp.seat_number, '') AS seat,
                       COALESCE(bp.checked_in, TRUE) AS checked_in,
                       COALESCE(bp.dcs_provider, 's7_dcs') AS dcs_provider,
                       COALESCE(bp.passenger_phone, p.phone) AS phone
                FROM dictionaries.boarding_passes bp
                JOIN data.flights f ON f.id = bp.flight_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                WHERE UPPER(f.flight_number) = ?
                  AND (f.scheduled_departure AT TIME ZONE 'UTC')::date = ?
                ORDER BY bp.seat_number NULLS LAST
                LIMIT 500
                """;
        return jdbc.query(sql, JdbcIngestRepository::mapDcsPassenger, norm(flightNumber), Date.valueOf(flightDate));
    }

    @Override
    public List<StoredCheckIn> latestCheckIns(int limit) {
        String sql = """
                SELECT bp.id,
                       COALESCE(bp.event_id, 'BP-' || bp.id) AS event_id,
                       bp.flight_id,
                       bp.passenger_id,
                       f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'UTC')::date AS flight_date,
                       TRIM(dep.iata_code) AS origin,
                       TRIM(arr.iata_code) AS destination,
                       COALESCE(p.surname, p.full_name) AS surname,
                       COALESCE(p.given_name, '') AS given_name,
                       COALESCE(p.citizenship, 'RU') AS citizenship,
                       COALESCE(p.document_type, 'LEGACY') AS document_type,
                       COALESCE(p.document_number, '') AS document_number,
                       COALESCE(bp.passenger_phone, p.phone) AS phone,
                       COALESCE(bp.pnr, '') AS pnr,
                       COALESCE(bp.seat_number, '') AS seat,
                       COALESCE(bp.compartment, 'Y') AS compartment,
                       COALESCE(bp.barcode, '') AS barcode,
                       COALESCE(bp.dcs_provider, 's7_dcs') AS dcs_provider,
                       COALESCE(bp.checked_in_at, bp.scanned_at) AS checked_in_at,
                       bp.scanned_at AS received_at
                FROM dictionaries.boarding_passes bp
                JOIN data.flights f ON f.id = bp.flight_id
                JOIN data.airports dep ON dep.id = f.departure_airport_id
                JOIN data.airports arr ON arr.id = f.arrival_airport_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                ORDER BY bp.id DESC
                LIMIT ?
                """;
        return jdbc.query(sql, JdbcIngestRepository::mapStoredCheckIn, limit);
    }

    @Override
    public IngestStats stats(long duplicatesRejected) {
        Long pax = jdbc.queryForObject("SELECT COUNT(*) FROM data.passengers", Long.class);
        Long fl = jdbc.queryForObject("SELECT COUNT(*) FROM data.flights", Long.class);
        Long ci = jdbc.queryForObject("SELECT COUNT(*) FROM dictionaries.boarding_passes", Long.class);
        Timestamp last = jdbc.queryForObject("SELECT MAX(scanned_at) FROM dictionaries.boarding_passes", Timestamp.class);
        return new IngestStats(
                "postgresql",
                pax == null ? 0 : pax,
                fl == null ? 0 : fl,
                ci == null ? 0 : ci,
                duplicatesRejected,
                last == null ? null : last.toLocalDateTime());
    }

    private Optional<StoredCheckIn> findStoredById(long id) {
        String sql = """
                SELECT bp.id,
                       COALESCE(bp.event_id, 'BP-' || bp.id) AS event_id,
                       bp.flight_id,
                       bp.passenger_id,
                       f.flight_number,
                       (f.scheduled_departure AT TIME ZONE 'UTC')::date AS flight_date,
                       TRIM(dep.iata_code) AS origin,
                       TRIM(arr.iata_code) AS destination,
                       COALESCE(p.surname, p.full_name) AS surname,
                       COALESCE(p.given_name, '') AS given_name,
                       COALESCE(p.citizenship, 'RU') AS citizenship,
                       COALESCE(p.document_type, 'LEGACY') AS document_type,
                       COALESCE(p.document_number, '') AS document_number,
                       COALESCE(bp.passenger_phone, p.phone) AS phone,
                       COALESCE(bp.pnr, '') AS pnr,
                       COALESCE(bp.seat_number, '') AS seat,
                       COALESCE(bp.compartment, 'Y') AS compartment,
                       COALESCE(bp.barcode, '') AS barcode,
                       COALESCE(bp.dcs_provider, 's7_dcs') AS dcs_provider,
                       COALESCE(bp.checked_in_at, bp.scanned_at) AS checked_in_at,
                       bp.scanned_at AS received_at
                FROM dictionaries.boarding_passes bp
                JOIN data.flights f ON f.id = bp.flight_id
                JOIN data.airports dep ON dep.id = f.departure_airport_id
                JOIN data.airports arr ON arr.id = f.arrival_airport_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                WHERE bp.id = ?
                """;
        List<StoredCheckIn> list = jdbc.query(sql, JdbcIngestRepository::mapStoredCheckIn, id);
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
                rs.getBoolean("checked_in"),
                parseProvider(rs.getString("dcs_provider")),
                rs.getString("phone"));
    }

    private static StoredCheckIn mapStoredCheckIn(ResultSet rs, int rowNum) throws SQLException {
        Timestamp ciAt = rs.getTimestamp("checked_in_at");
        Timestamp recAt = rs.getTimestamp("received_at");
        return new StoredCheckIn(
                rs.getLong("id"),
                rs.getString("event_id"),
                rs.getLong("flight_id"),
                rs.getLong("passenger_id"),
                rs.getString("flight_number"),
                rs.getDate("flight_date").toLocalDate(),
                rs.getString("origin"),
                rs.getString("destination"),
                rs.getString("surname"),
                rs.getString("given_name"),
                rs.getString("citizenship"),
                rs.getString("document_type"),
                rs.getString("document_number"),
                rs.getString("phone"),
                rs.getString("pnr"),
                rs.getString("seat"),
                rs.getString("compartment"),
                rs.getString("barcode"),
                parseProvider(rs.getString("dcs_provider")),
                ciAt == null ? LocalDateTime.now() : ciAt.toLocalDateTime(),
                recAt == null ? LocalDateTime.now() : recAt.toLocalDateTime());
    }

    private static OffsetDateTime toUtc(LocalDateTime ldt) {
        return OffsetDateTime.of(ldt, ZoneOffset.UTC);
    }

    private static DcsProvider parseProvider(String raw) {
        if (raw == null) return DcsProvider.S7_DCS;
        try {
            return DcsProvider.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return DcsProvider.S7_DCS;
        }
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
