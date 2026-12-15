package ru.skycare.dcs.infra;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestFlight;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.domain.IngestStats;
import ru.skycare.dcs.domain.StoredCheckIn;

/**
 * Реализация хранилища DCS-данных поверх общей PostgreSQL-схемы команды SkyCare:
 * airlines, airports, flights, passengers, boarding_passes.
 * Использует атомарные INSERT ... ON CONFLICT и кеширование справочников (airlines / airports).
 */
public class JdbcIngestRepository implements IngestRepository {
    private static final Map<String, String[]> AIRPORT_META = Map.ofEntries(
            Map.entry("DME", new String[]{"Домодедово", "Москва", "Россия"}),
            Map.entry("SVO", new String[]{"Шереметьево", "Москва", "Россия"}),
            Map.entry("VKO", new String[]{"Внуково", "Москва", "Россия"}),
            Map.entry("LED", new String[]{"Пулково", "Санкт-Петербург", "Россия"}),
            Map.entry("OVB", new String[]{"Толмачёво", "Новосибирск", "Россия"}),
            Map.entry("AER", new String[]{"Сочи", "Сочи", "Россия"}),
            Map.entry("KZN", new String[]{"Казань", "Казань", "Россия"}),
            Map.entry("SVX", new String[]{"Кольцово", "Екатеринбург", "Россия"}),
            Map.entry("IKT", new String[]{"Иркутск", "Иркутск", "Россия"}),
            Map.entry("KGD", new String[]{"Храброво", "Калининград", "Россия"}),
            Map.entry("MRV", new String[]{"Минеральные Воды", "Минеральные Воды", "Россия"}),
            Map.entry("UFA", new String[]{"Уфа", "Уфа", "Россия"}),
            Map.entry("KUF", new String[]{"Курумоч", "Самара", "Россия"}),
            Map.entry("GOJ", new String[]{"Стригино", "Нижний Новгород", "Россия"}),
            Map.entry("VOG", new String[]{"Гумрак", "Волгоград", "Россия"}),
            Map.entry("VVO", new String[]{"Кневичи", "Владивосток", "Россия"}),
            Map.entry("KHV", new String[]{"Новый", "Хабаровск", "Россия"}),
            Map.entry("KJA", new String[]{"Емельяново", "Красноярск", "Россия"}),
            Map.entry("IST", new String[]{"Istanbul Airport", "Стамбул", "Турция"}),
            Map.entry("AYT", new String[]{"Antalya Airport", "Анталья", "Турция"}),
            Map.entry("DXB", new String[]{"Dubai International", "Дубай", "ОАЭ"}),
            Map.entry("ALA", new String[]{"Алматы", "Алматы", "Казахстан"}),
            Map.entry("TAS", new String[]{"Ташкент", "Ташкент", "Узбекистан"}),
            Map.entry("PEK", new String[]{"Beijing Capital", "Пекин", "Китай"}),
            Map.entry("EVN", new String[]{"Звартноц", "Ереван", "Армения"}),
            Map.entry("MSQ", new String[]{"Минск-2", "Минск", "Беларусь"})
    );

    private static final Map<String, String> AIRLINE_NAMES = Map.of(
            "S7", "S7 Airlines",
            "SU", "Аэрофлот",
            "U6", "Уральские авиалинии",
            "DP", "Победа",
            "UT", "UTair",
            "FV", "Россия"
    );

    private final JdbcTemplate jdbc;
    private final Map<String, Long> airlineCache = new ConcurrentHashMap<>();
    private final Map<String, Long> airportCache = new ConcurrentHashMap<>();

    public JdbcIngestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private long ensureAirlineId(String rawCarrier) {
        String code = norm(rawCarrier);
        if (code.isEmpty()) code = "S7";
        final String iata = code.length() > 2 ? code.substring(0, 2) : code;
        return airlineCache.computeIfAbsent(iata, k -> {
            List<Long> found = jdbc.query(
                    "SELECT id FROM data.airlines WHERE TRIM(iata_code) = ? LIMIT 1",
                    (rs, n) -> rs.getLong("id"), k);
            if (!found.isEmpty()) return found.get(0);
            String name = AIRLINE_NAMES.getOrDefault(k, "Airline " + k);
            jdbc.update(
                    "INSERT INTO data.airlines (name, iata_code) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    name, k);
            Long id = jdbc.queryForObject(
                    "SELECT id FROM data.airlines WHERE TRIM(iata_code) = ? LIMIT 1",
                    Long.class, k);
            return id == null ? 1L : id;
        });
    }

    private long ensureAirportId(String rawIata) {
        String code = norm(rawIata);
        final String iata = code.length() > 3 ? code.substring(0, 3) : code;
        return airportCache.computeIfAbsent(iata, k -> {
            List<Long> found = jdbc.query(
                    "SELECT id FROM data.airports WHERE TRIM(iata_code) = ? LIMIT 1",
                    (rs, n) -> rs.getLong("id"), k);
            if (!found.isEmpty()) return found.get(0);
            String[] meta = AIRPORT_META.getOrDefault(k, new String[]{"Airport " + k, k, "Unknown"});
            jdbc.update(
                    "INSERT INTO data.airports (iata_code, name, city, country) VALUES (?, ?, ?, ?) ON CONFLICT (iata_code) DO NOTHING",
                    k, meta[0], meta[1], meta[2]);
            Long id = jdbc.queryForObject(
                    "SELECT id FROM data.airports WHERE TRIM(iata_code) = ? LIMIT 1",
                    Long.class, k);
            return id == null ? 1L : id;
        });
    }

    @Override
    public long upsertFlight(IngestFlight f) {
        long airlineId = ensureAirlineId(f.carrier());
        long depId = ensureAirportId(f.origin());
        long arrId = ensureAirportId(f.destination());
        OffsetDateTime schedUtc = toUtc(f.scheduledDeparture());

        String sql = """
                INSERT INTO data.flights
                  (airline_id, flight_number, departure_airport_id, arrival_airport_id, scheduled_departure)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (flight_number, scheduled_departure) DO UPDATE SET
                  airline_id = EXCLUDED.airline_id,
                  departure_airport_id = EXCLUDED.departure_airport_id,
                  arrival_airport_id = EXCLUDED.arrival_airport_id
                RETURNING id
                """;
        Long id = jdbc.queryForObject(sql, Long.class,
                airlineId, norm(f.flightNumber()), depId, arrId, schedUtc);
        return id == null ? 0L : id;
    }

    @Override
    public int upsertFlightsBatch(List<IngestFlight> flights) {
        // Предварительно прогреваем справочники, чтобы батч шёл без лишних запросов на каждую строку
        for (IngestFlight f : flights) {
            ensureAirlineId(f.carrier());
            ensureAirportId(f.origin());
            ensureAirportId(f.destination());
        }
        String sql = """
                INSERT INTO data.flights
                  (airline_id, flight_number, departure_airport_id, arrival_airport_id, scheduled_departure)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (flight_number, scheduled_departure) DO UPDATE SET
                  airline_id = EXCLUDED.airline_id,
                  departure_airport_id = EXCLUDED.departure_airport_id,
                  arrival_airport_id = EXCLUDED.arrival_airport_id
                """;
        int[] counts = jdbc.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                IngestFlight f = flights.get(i);
                ps.setLong(1, ensureAirlineId(f.carrier()));
                ps.setString(2, norm(f.flightNumber()));
                ps.setLong(3, ensureAirportId(f.origin()));
                ps.setLong(4, ensureAirportId(f.destination()));
                ps.setObject(5, toUtc(f.scheduledDeparture()));
            }

            @Override
            public int getBatchSize() {
                return flights.size();
            }
        });
        return counts.length;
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
                "SELECT id FROM data.flights WHERE flight_number = ? AND (scheduled_departure AT TIME ZONE 'UTC')::date = ? ORDER BY id LIMIT 1",
                (rs, rowNum) -> rs.getLong("id"),
                norm(flightNumber), Date.valueOf(flightDate));
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    @Override
    public Optional<StoredCheckIn> insertCheckInIfAbsent(long flightId, long passengerId, IngestCheckIn c) {
        OffsetDateTime checkedAt = toUtc(c.checkedInAt() == null ? LocalDateTime.now() : c.checkedInAt());
        String sql = """
                INSERT INTO dictionaries.boarding_passes
                  (passenger_id, flight_id, seat_number, scanned_at,
                   event_id, pnr, compartment, sequence_number, barcode, dcs_provider, checked_in, checked_in_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?, ?, ?, ?, ?, ?, TRUE, ?)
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
                       COALESCE(bp.dcs_provider, 's7_dcs') AS dcs_provider
                FROM dictionaries.boarding_passes bp
                JOIN data.flights f ON f.id = bp.flight_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                WHERE f.flight_number = ?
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
                       COALESCE(bp.dcs_provider, 's7_dcs') AS dcs_provider
                FROM dictionaries.boarding_passes bp
                JOIN data.flights f ON f.id = bp.flight_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                WHERE f.flight_number = ?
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
                parseProvider(rs.getString("dcs_provider")));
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
