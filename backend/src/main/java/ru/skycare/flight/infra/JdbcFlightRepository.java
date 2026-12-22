package ru.skycare.flight.infra;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.common.time.MoscowTime;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightCalendarDay;
import ru.skycare.flight.domain.FlightPage;
import ru.skycare.flight.domain.FlightRepository;
import ru.skycare.flight.domain.FlightSearchQuery;
import ru.skycare.flight.domain.FlightStatus;

/**
 * Реализация FlightRepository поверх 9-табличной схемы PostgreSQL
 * (dictionaries.airlines, dictionaries.airports, dictionaries.users, data.flights, data.delays).
 * Триггер trg_delays_sync_flight автоматически синхронизирует data.flights.actual_departure и status.
 */
public class JdbcFlightRepository implements FlightRepository {
    private static final Map<String, String[]> AIRPORT_META = Map.ofEntries(
            Map.entry("DME", new String[]{"Домодедово", "Москва", "Europe/Moscow"}),
            Map.entry("SVO", new String[]{"Шереметьево", "Москва", "Europe/Moscow"}),
            Map.entry("VKO", new String[]{"Внуково", "Москва", "Europe/Moscow"}),
            Map.entry("LED", new String[]{"Пулково", "Санкт-Петербург", "Europe/Moscow"}),
            Map.entry("OVB", new String[]{"Толмачёво", "Новосибирск", "Asia/Novosibirsk"}),
            Map.entry("AER", new String[]{"Сочи", "Сочи", "Europe/Moscow"}),
            Map.entry("KZN", new String[]{"Казань", "Казань", "Europe/Moscow"}),
            Map.entry("SVX", new String[]{"Кольцово", "Екатеринбург", "Asia/Yekaterinburg"}),
            Map.entry("IKT", new String[]{"Иркутск", "Иркутск", "Asia/Irkutsk"}),
            Map.entry("KGD", new String[]{"Храброво", "Калининград", "Europe/Kaliningrad"}),
            Map.entry("MRV", new String[]{"Минеральные Воды", "Минеральные Воды", "Europe/Moscow"}),
            Map.entry("UFA", new String[]{"Уфа", "Уфа", "Asia/Yekaterinburg"}),
            Map.entry("KUF", new String[]{"Курумоч", "Самара", "Europe/Samara"}),
            Map.entry("GOJ", new String[]{"Стригино", "Нижний Новгород", "Europe/Moscow"}),
            Map.entry("VOG", new String[]{"Гумрак", "Волгоград", "Europe/Volgograd"}),
            Map.entry("VVO", new String[]{"Кневичи", "Владивосток", "Asia/Vladivostok"}),
            Map.entry("KHV", new String[]{"Новый", "Хабаровск", "Asia/Vladivostok"}),
            Map.entry("KJA", new String[]{"Емельяново", "Красноярск", "Asia/Krasnoyarsk"}),
            Map.entry("IST", new String[]{"Istanbul Airport", "Стамбул", "Europe/Istanbul"}),
            Map.entry("AYT", new String[]{"Antalya Airport", "Анталья", "Europe/Istanbul"}),
            Map.entry("DXB", new String[]{"Dubai International", "Дубай", "Asia/Dubai"}),
            Map.entry("ALA", new String[]{"Алматы", "Алматы", "Asia/Almaty"}),
            Map.entry("TAS", new String[]{"Ташкент", "Ташкент", "Asia/Tashkent"}),
            Map.entry("PEK", new String[]{"Beijing Capital", "Пекин", "Asia/Shanghai"}),
            Map.entry("EVN", new String[]{"Звартноц", "Ереван", "Asia/Yerevan"}),
            Map.entry("MSQ", new String[]{"Минск-2", "Минск", "Europe/Minsk"})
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
                   (f.scheduled_departure AT TIME ZONE 'Europe/Moscow') AS scheduled_msk,
                   (COALESCE(d.new_departure_time, f.actual_departure) AT TIME ZONE 'Europe/Moscow') AS actual_msk,
                   d.reason AS delay_reason
            FROM data.flights f
            JOIN dictionaries.airlines a ON a.id = f.airline_id
            JOIN dictionaries.airports dep ON dep.id = f.departure_airport_id
            JOIN dictionaries.airports arr ON arr.id = f.arrival_airport_id
            LEFT JOIN LATERAL (
                SELECT fd.new_departure_time, fd.reason
                FROM data.delays fd
                WHERE fd.flight_id = f.id
                ORDER BY fd.recorded_at DESC, fd.id DESC
                LIMIT 1
            ) d ON TRUE
            """;

    public static final int DEFAULT_WINDOW_HOURS = 48;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final int windowHours;
    private final Map<String, Long> airlineCache = new ConcurrentHashMap<>();
    private final Map<String, Long> airportCache = new ConcurrentHashMap<>();

    public JdbcFlightRepository(JdbcTemplate jdbc) {
        this(jdbc, MoscowTime.systemClock(), DEFAULT_WINDOW_HOURS);
    }

    public JdbcFlightRepository(JdbcTemplate jdbc, Clock clock) {
        this(jdbc, clock, DEFAULT_WINDOW_HOURS);
    }

    public JdbcFlightRepository(JdbcTemplate jdbc, Clock clock, int windowHours) {
        this.jdbc = jdbc;
        this.clock = clock == null ? MoscowTime.systemClock() : clock;
        this.windowHours = Math.max(1, windowHours);
    }

    private long ensureAirlineId(String rawCarrier) {
        String code = norm(rawCarrier);
        if (code.isEmpty()) code = "S7";
        final String iata = code.length() > 3 ? code.substring(0, 3) : code;
        return airlineCache.computeIfAbsent(iata, k -> {
            List<Long> found = jdbc.query(
                    "SELECT id FROM dictionaries.airlines WHERE TRIM(iata_code) = ? LIMIT 1",
                    (rs, n) -> rs.getLong("id"), k);
            if (!found.isEmpty()) return found.get(0);
            String name = AIRLINE_NAMES.getOrDefault(k, "Airline " + k);
            jdbc.update(
                    "INSERT INTO dictionaries.airlines (iata_code, name) VALUES (?, ?) ON CONFLICT (iata_code) DO NOTHING",
                    k, name);
            Long id = jdbc.queryForObject(
                    "SELECT id FROM dictionaries.airlines WHERE TRIM(iata_code) = ? LIMIT 1",
                    Long.class, k);
            return id == null ? 1L : id;
        });
    }

    private long ensureAirportId(String rawIata) {
        String code = norm(rawIata);
        final String iata = code.length() > 3 ? code.substring(0, 3) : code;
        return airportCache.computeIfAbsent(iata, k -> {
            List<Long> found = jdbc.query(
                    "SELECT id FROM dictionaries.airports WHERE TRIM(iata_code) = ? LIMIT 1",
                    (rs, n) -> rs.getLong("id"), k);
            if (!found.isEmpty()) return found.get(0);
            String[] meta = AIRPORT_META.getOrDefault(k, new String[]{"Airport " + k, k, "Europe/Moscow"});
            jdbc.update(
                    "INSERT INTO dictionaries.airports (iata_code, name, city, timezone) VALUES (?, ?, ?, ?) ON CONFLICT (iata_code) DO NOTHING",
                    k, meta[0], meta[1], meta[2]);
            Long id = jdbc.queryForObject(
                    "SELECT id FROM dictionaries.airports WHERE TRIM(iata_code) = ? LIMIT 1",
                    Long.class, k);
            return id == null ? 1L : id;
        });
    }

    private Long resolveAirlineUserId() {
        List<Long> ids = jdbc.query(
                "SELECT id FROM dictionaries.users WHERE role = 'airline_staff' AND is_active = TRUE ORDER BY id LIMIT 1",
                (rs, n) -> rs.getLong("id"));
        if (!ids.isEmpty()) return ids.get(0);
        return jdbc.query("SELECT id FROM dictionaries.users ORDER BY id LIMIT 1", (rs, n) -> rs.getLong("id"))
                .stream().findFirst().orElse(null);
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
                SELECT_BASE + " WHERE UPPER(f.flight_number) = ? AND (f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date = ? ORDER BY f.id LIMIT 1",
                JdbcFlightRepository::mapFlight,
                norm(flightNumber), Date.valueOf(date));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Flight> findAll() {
        LocalDateTime nowMsk = LocalDateTime.now(clock);
        OffsetDateTime fromMsk = MoscowTime.toOffsetDateTime(nowMsk);
        OffsetDateTime toMsk = MoscowTime.toOffsetDateTime(nowMsk.plusHours(windowHours));
        return jdbc.query(
                SELECT_BASE + """
                        WHERE COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) > ?
                          AND COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) <= ?
                        ORDER BY (COALESCE(d.new_departure_time, f.actual_departure) IS NULL),
                                 COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) ASC,
                                 f.id ASC
                        LIMIT 500
                        """,
                JdbcFlightRepository::mapFlight,
                fromMsk, toMsk);
    }

    @Override
    public List<FlightCalendarDay> calendar(int days) {
        int safeDays = Math.max(1, Math.min(days, 120));
        LocalDateTime nowMsk = LocalDateTime.now(clock);
        OffsetDateTime fromMsk = MoscowTime.toOffsetDateTime(nowMsk);
        OffsetDateTime toMsk = MoscowTime.toOffsetDateTime(nowMsk.plusDays(safeDays));
        String sql = """
                SELECT (COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) AT TIME ZONE 'Europe/Moscow')::date AS day_date,
                       COUNT(*) AS total_flights,
                       COUNT(*) FILTER (WHERE COALESCE(d.new_departure_time, f.actual_departure) > f.scheduled_departure) AS delayed_flights
                FROM data.flights f
                LEFT JOIN LATERAL (
                    SELECT fd.new_departure_time
                    FROM data.delays fd
                    WHERE fd.flight_id = f.id
                    ORDER BY fd.recorded_at DESC, fd.id DESC
                    LIMIT 1
                ) d ON TRUE
                WHERE COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) > ?
                  AND COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) <= ?
                GROUP BY day_date
                ORDER BY day_date ASC
                """;
        return jdbc.query(sql, (rs, n) -> new FlightCalendarDay(
                rs.getDate("day_date").toLocalDate(),
                rs.getLong("total_flights"),
                rs.getLong("delayed_flights")),
                fromMsk, toMsk);
    }

    @Override
    public FlightPage search(FlightSearchQuery query) {
        LocalDateTime nowMsk = LocalDateTime.now(clock);
        OffsetDateTime fromMsk = MoscowTime.toOffsetDateTime(nowMsk);
        StringBuilder where = new StringBuilder(
                " WHERE COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) > ?");
        List<Object> params = new ArrayList<>();
        params.add(fromMsk);

        if (query.date() != null) {
            where.append(" AND (COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) AT TIME ZONE 'Europe/Moscow')::date = ?");
            params.add(Date.valueOf(query.date()));
        }
        if (query.fromDate() != null) {
            where.append(" AND (COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) AT TIME ZONE 'Europe/Moscow')::date >= ?");
            params.add(Date.valueOf(query.fromDate()));
        }
        if (query.toDate() != null) {
            where.append(" AND (COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) AT TIME ZONE 'Europe/Moscow')::date <= ?");
            params.add(Date.valueOf(query.toDate()));
        }
        if (query.status() == FlightStatus.DELAYED) {
            where.append(" AND COALESCE(d.new_departure_time, f.actual_departure) > f.scheduled_departure");
        } else if (query.status() == FlightStatus.SCHEDULED) {
            where.append(" AND (COALESCE(d.new_departure_time, f.actual_departure) IS NULL OR COALESCE(d.new_departure_time, f.actual_departure) <= f.scheduled_departure)");
        }
        if (query.airport() != null) {
            String code = norm(query.airport());
            where.append(" AND (UPPER(TRIM(dep.iata_code)) = ? OR UPPER(TRIM(arr.iata_code)) = ?)");
            params.add(code);
            params.add(code);
        }
        if (query.q() != null) {
            String pattern = "%" + escapeLike(norm(query.q())) + "%";
            where.append(" AND (UPPER(f.flight_number) LIKE ? ESCAPE '\\' OR UPPER(TRIM(dep.iata_code)) LIKE ? ESCAPE '\\' OR UPPER(TRIM(arr.iata_code)) LIKE ? ESCAPE '\\')");
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }

        String fromJoins = """
                FROM data.flights f
                JOIN dictionaries.airlines a ON a.id = f.airline_id
                JOIN dictionaries.airports dep ON dep.id = f.departure_airport_id
                JOIN dictionaries.airports arr ON arr.id = f.arrival_airport_id
                LEFT JOIN LATERAL (
                    SELECT fd.new_departure_time, fd.reason
                    FROM data.delays fd
                    WHERE fd.flight_id = f.id
                    ORDER BY fd.recorded_at DESC, fd.id DESC
                    LIMIT 1
                ) d ON TRUE
                """;
        Long totalObj = jdbc.queryForObject("SELECT COUNT(*) " + fromJoins + where, Long.class, params.toArray());
        long total = totalObj == null ? 0L : totalObj;
        long offset = query.offset();
        if (total == 0L || offset >= total) {
            return new FlightPage(List.of(), total, false);
        }

        List<Object> dataParams = new ArrayList<>(params.size() + 2);
        dataParams.addAll(params);
        dataParams.add(query.size());
        dataParams.add(offset);

        String dataSql = SELECT_BASE + where + """
                 ORDER BY (COALESCE(d.new_departure_time, f.actual_departure) IS NULL OR COALESCE(d.new_departure_time, f.actual_departure) <= f.scheduled_departure),
                          COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) ASC,
                          f.id ASC
                 LIMIT ? OFFSET ?
                """;
        List<Flight> items = jdbc.query(dataSql, JdbcFlightRepository::mapFlight, dataParams.toArray());
        return new FlightPage(items, total, offset + items.size() < total);
    }

    @Override
    public void save(Flight flight) {
        Long dbId = parseDbId(flight.id());
        if (dbId == null || flight.actualDeparture() == null) {
            return;
        }
        Long userId = resolveAirlineUserId();
        OffsetDateTime newDepMsk = MoscowTime.toOffsetDateTime(flight.actualDeparture());
        jdbc.update(
                "INSERT INTO data.delays (flight_id, delay_minutes, new_departure_time, reason, recorded_by) VALUES (?, ?, ?, ?, ?)",
                dbId, Math.max(0, flight.delayMinutes()), newDepMsk, flight.delayReason(), userId);
    }

    @Override
    public Flight upsert(Flight flight) {
        long airlineId = ensureAirlineId(flight.carrier());
        long depId = ensureAirportId(flight.origin());
        long arrId = ensureAirportId(flight.destination());
        OffsetDateTime schedMsk = MoscowTime.toOffsetDateTime(flight.scheduledDeparture());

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
                airlineId, norm(flight.flightNumber()), depId, arrId, schedMsk);
        long id = dbId == null ? 0L : dbId;

        if (id > 0 && flight.actualDeparture() != null && !flight.actualDeparture().isBefore(flight.scheduledDeparture())) {
            Long userId = resolveAirlineUserId();
            OffsetDateTime newDepMsk = MoscowTime.toOffsetDateTime(flight.actualDeparture());
            jdbc.update(
                    "INSERT INTO data.delays (flight_id, delay_minutes, new_departure_time, reason, recorded_by) VALUES (?, ?, ?, ?, ?)",
                    id, Math.max(0, flight.delayMinutes()), newDepMsk, flight.delayReason(), userId);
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
                ps.setObject(5, MoscowTime.toOffsetDateTime(f.scheduledDeparture()));
            }

            @Override
            public int getBatchSize() {
                return flights.size();
            }
        });
        for (Flight f : flights) {
            if (f.actualDeparture() != null && !f.actualDeparture().isBefore(f.scheduledDeparture()) && f.delayMinutes() > 0) {
                findByNumberAndDate(f.carrier(), f.flightNumber(), f.flightDate()).ifPresent(saved -> {
                    saved.applyDelay(f.actualDeparture(), f.delaySource(), f.delayReason());
                    save(saved);
                });
            }
        }
        return counts.length;
    }

    @Override
    public List<String> deleteDepartedBefore(LocalDateTime cutoff) {
        if (cutoff == null) {
            return List.of();
        }
        OffsetDateTime cutoffMsk = MoscowTime.toOffsetDateTime(cutoff);
        return jdbc.query(
                "DELETE FROM data.flights WHERE COALESCE(actual_departure, scheduled_departure) <= ? RETURNING id",
                (rs, n) -> "FL-" + rs.getLong("id"),
                cutoffMsk);
    }

    private static Flight mapFlight(ResultSet rs, int rowNum) throws SQLException {
        long dbId = rs.getLong("id");
        Timestamp schedTs = rs.getTimestamp("scheduled_msk");
        LocalDateTime sched = schedTs.toLocalDateTime();
        Flight fl = new Flight(
                "FL-" + dbId,
                rs.getString("carrier"),
                rs.getString("flight_number"),
                sched.toLocalDate(),
                rs.getString("origin"),
                rs.getString("destination"),
                sched);
        Timestamp actTs = rs.getTimestamp("actual_msk");
        if (actTs != null) {
            LocalDateTime actual = actTs.toLocalDateTime();
            if (!actual.isBefore(sched)) {
                fl.applyDelay(actual, DelaySource.MANUAL, rs.getString("delay_reason"));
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

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
