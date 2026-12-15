package ru.skycare.flight.infra;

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
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

/**
 * Реализация FlightRepository поверх реальных таблиц data.flights + dictionaries.flight_delays общей БД команды.
 * Все записи о рейсах и задержках вносит исключительно сотрудник авиакомпании.
 */
public class JdbcFlightRepository implements FlightRepository {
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

    private static final String SELECT_BASE = """
            SELECT f.id,
                   TRIM(a.iata_code) AS carrier,
                   f.flight_number,
                   TRIM(dep.iata_code) AS origin,
                   TRIM(arr.iata_code) AS destination,
                   (f.scheduled_departure AT TIME ZONE 'UTC') AS scheduled_utc,
                   (d.new_departure_time AT TIME ZONE 'UTC') AS actual_utc
            FROM data.flights f
            JOIN data.airlines a ON a.id = f.airline_id
            JOIN data.airports dep ON dep.id = f.departure_airport_id
            JOIN data.airports arr ON arr.id = f.arrival_airport_id
            LEFT JOIN LATERAL (
                SELECT fd.new_departure_time
                FROM dictionaries.flight_delays fd
                WHERE fd.flight_id = f.id
                ORDER BY fd.recorded_at DESC, fd.id DESC
                LIMIT 1
            ) d ON TRUE
            """;

    private final JdbcTemplate jdbc;
    private final Map<String, Long> airlineCache = new ConcurrentHashMap<>();
    private final Map<String, Long> airportCache = new ConcurrentHashMap<>();

    public JdbcFlightRepository(JdbcTemplate jdbc) {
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

    private long resolveAirlineEmployeeId() {
        List<Long> ids = jdbc.query(
                "SELECT id FROM data.employees WHERE role = 'airline_employee' ORDER BY id LIMIT 1",
                (rs, n) -> rs.getLong("id"));
        if (!ids.isEmpty()) return ids.get(0);
        return jdbc.query("SELECT id FROM data.employees ORDER BY id LIMIT 1", (rs, n) -> rs.getLong("id"))
                .stream().findFirst().orElse(1L);
    }

    @Override
    public Optional<Flight> findById(String id) {
        Long dbId = parseDbId(id);
        if (dbId == null) return Optional.empty();
        List<Flight> rows = jdbc.query(SELECT_BASE + " WHERE f.id = ?", JdbcFlightRepository::mapFlight, dbId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<Flight> findByNumberAndDate(String carrier, String flightNumber, LocalDate date) {
        List<Flight> rows = jdbc.query(
                SELECT_BASE + " WHERE UPPER(f.flight_number) = ? AND (f.scheduled_departure AT TIME ZONE 'UTC')::date = ? ORDER BY f.id LIMIT 1",
                JdbcFlightRepository::mapFlight,
                norm(flightNumber), Date.valueOf(date));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Flight> findAll() {
        return jdbc.query(SELECT_BASE + " ORDER BY (d.new_departure_time IS NULL), f.id DESC LIMIT 500",
                JdbcFlightRepository::mapFlight);
    }

    @Override
    public void save(Flight flight) {
        Long dbId = parseDbId(flight.id());
        if (dbId == null || flight.actualDeparture() == null) {
            return;
        }
        long empId = resolveAirlineEmployeeId();
        OffsetDateTime newDepUtc = OffsetDateTime.of(flight.actualDeparture(), ZoneOffset.UTC);
        jdbc.update(
                "INSERT INTO dictionaries.flight_delays (flight_id, delay_minutes, new_departure_time, recorded_by) VALUES (?, ?, ?, ?)",
                dbId, Math.max(0, flight.delayMinutes()), newDepUtc, empId);
    }

    @Override
    public Flight upsert(Flight flight) {
        long airlineId = ensureAirlineId(flight.carrier());
        long depId = ensureAirportId(flight.origin());
        long arrId = ensureAirportId(flight.destination());
        OffsetDateTime schedUtc = OffsetDateTime.of(flight.scheduledDeparture(), ZoneOffset.UTC);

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
        Long dbId = jdbc.queryForObject(sql, Long.class,
                airlineId, norm(flight.flightNumber()), depId, arrId, schedUtc);
        long id = dbId == null ? 0L : dbId;

        if (id > 0 && flight.actualDeparture() != null && !flight.actualDeparture().isBefore(flight.scheduledDeparture())) {
            long empId = resolveAirlineEmployeeId();
            OffsetDateTime newDepUtc = OffsetDateTime.of(flight.actualDeparture(), ZoneOffset.UTC);
            jdbc.update(
                    "INSERT INTO dictionaries.flight_delays (flight_id, delay_minutes, new_departure_time, recorded_by) VALUES (?, ?, ?, ?)",
                    id, Math.max(0, flight.delayMinutes()), newDepUtc, empId);
        }

        return findById("FL-" + id).orElse(flight);
    }

    @Override
    public int upsertBatch(List<Flight> flights) {
        for (Flight f : flights) {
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
                Flight f = flights.get(i);
                ps.setLong(1, ensureAirlineId(f.carrier()));
                ps.setString(2, norm(f.flightNumber()));
                ps.setLong(3, ensureAirportId(f.origin()));
                ps.setLong(4, ensureAirportId(f.destination()));
                ps.setObject(5, OffsetDateTime.of(f.scheduledDeparture(), ZoneOffset.UTC));
            }

            @Override
            public int getBatchSize() {
                return flights.size();
            }
        });
        // Записываем задержки, если они переданы вместе с расписанием
        for (Flight f : flights) {
            if (f.actualDeparture() != null && !f.actualDeparture().isBefore(f.scheduledDeparture()) && f.delayMinutes() > 0) {
                findByNumberAndDate(f.carrier(), f.flightNumber(), f.flightDate()).ifPresent(saved -> {
                    saved.applyDelay(f.actualDeparture(), f.delaySource());
                    save(saved);
                });
            }
        }
        return counts.length;
    }

    private static Flight mapFlight(ResultSet rs, int rowNum) throws SQLException {
        long dbId = rs.getLong("id");
        Timestamp schedTs = rs.getTimestamp("scheduled_utc");
        LocalDateTime sched = schedTs.toLocalDateTime();
        Flight fl = new Flight(
                "FL-" + dbId,
                rs.getString("carrier"),
                rs.getString("flight_number"),
                sched.toLocalDate(),
                rs.getString("origin"),
                rs.getString("destination"),
                sched);
        Timestamp actTs = rs.getTimestamp("actual_utc");
        if (actTs != null) {
            LocalDateTime actual = actTs.toLocalDateTime();
            if (!actual.isBefore(sched)) {
                fl.applyDelay(actual, DelaySource.MANUAL);
            }
        }
        return fl;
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
