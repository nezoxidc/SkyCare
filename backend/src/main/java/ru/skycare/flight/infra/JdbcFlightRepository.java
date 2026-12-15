package ru.skycare.flight.infra;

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
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

/**
 * Реализация FlightRepository поверх реальных таблиц flights + flight_delays общей БД команды.
 * Исключает расхождения между таблицей flights в PostgreSQL и табло рейсов в API/вебе.
 */
public class JdbcFlightRepository implements FlightRepository {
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

    public JdbcFlightRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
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
        return jdbc.query(SELECT_BASE + " ORDER BY (d.new_departure_time IS NULL), f.id LIMIT 500",
                JdbcFlightRepository::mapFlight);
    }

    @Override
    public void save(Flight flight) {
        Long dbId = parseDbId(flight.id());
        if (dbId == null || flight.actualDeparture() == null) {
            return;
        }
        Long empId = jdbc.query("SELECT id FROM data.employees ORDER BY id LIMIT 1", (rs, n) -> rs.getLong("id"))
                .stream().findFirst().orElse(1L);
        OffsetDateTime newDepUtc = OffsetDateTime.of(flight.actualDeparture(), ZoneOffset.UTC);
        jdbc.update(
                "INSERT INTO dictionaries.flight_delays (flight_id, delay_minutes, new_departure_time, recorded_by) VALUES (?, ?, ?, ?)",
                dbId, Math.max(0, flight.delayMinutes()), newDepUtc, empId);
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
