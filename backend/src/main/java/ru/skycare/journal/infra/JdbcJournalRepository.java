package ru.skycare.journal.infra;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.journal.domain.JournalEntry;
import ru.skycare.journal.domain.JournalEvent;
import ru.skycare.journal.domain.JournalRepository;

/**
 * Гибридный журнал операций: объединяет события текущей сессии с реальной историей
 * из схем data и dictionaries PostgreSQL (задержки рейсов, выданные услуги, посадочные).
 */
public class JdbcJournalRepository implements JournalRepository {
    private final JdbcTemplate jdbc;
    private final List<JournalEntry> runtimeEntries = new CopyOnWriteArrayList<>();

    public JdbcJournalRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void add(JournalEntry entry) {
        runtimeEntries.add(entry);
    }

    @Override
    public List<JournalEntry> find(String flightId, ServiceType serviceType, int limit) {
        List<JournalEntry> merged = new ArrayList<>(runtimeEntries);
        merged.addAll(loadDelaysFromDb());
        merged.addAll(loadServicesFromDb());
        merged.addAll(loadBoardingPassesFromDb());

        return merged.stream()
                .filter(e -> flightId == null || flightId.equals(e.flightId()))
                .filter(e -> serviceType == null || serviceType == e.serviceType())
                .sorted(Comparator.comparing(JournalEntry::timestamp, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(Math.max(1, limit))
                .toList();
    }

    private List<JournalEntry> loadDelaysFromDb() {
        String sql = """
                SELECT fd.id, fd.flight_id, f.flight_number, fd.delay_minutes,
                       (fd.recorded_at AT TIME ZONE 'UTC') AS ts,
                       COALESCE(e.full_name, 'airline') AS actor,
                       (fd.new_departure_time AT TIME ZONE 'UTC') AS new_dep
                FROM dictionaries.flight_delays fd
                JOIN data.flights f ON f.id = fd.flight_id
                LEFT JOIN data.employees e ON e.id = fd.recorded_by
                ORDER BY fd.recorded_at DESC
                LIMIT 30
                """;
        return jdbc.query(sql, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("ts");
            Timestamp newDep = rs.getTimestamp("new_dep");
            String depStr = newDep == null ? "" : " · вылет " + newDep.toLocalDateTime().toLocalTime().toString().substring(0, 5);
            return new JournalEntry(
                    "DB-DLY-" + rs.getLong("id"),
                    ts == null ? LocalDateTime.now() : ts.toLocalDateTime(),
                    JournalEvent.FLIGHT_DELAY_UPDATED,
                    null,
                    null,
                    null,
                    "FL-" + rs.getLong("flight_id"),
                    rs.getString("flight_number"),
                    rs.getString("actor"),
                    "Задержка рейса " + rs.getString("flight_number") + " +" + rs.getInt("delay_minutes") + " мин" + depStr);
        });
    }

    private List<JournalEntry> loadServicesFromDb() {
        String sql = """
                SELECT ps.id, ps.service_type, ps.status,
                       COALESCE(ps.provided_at, ec.checked_at) AT TIME ZONE 'UTC' AS ts,
                       ec.flight_id, f.flight_number, p.full_name
                FROM dictionaries.provided_services ps
                JOIN dictionaries.eligibility_checks ec ON ec.id = ps.eligibility_check_id
                JOIN data.flights f ON f.id = ec.flight_id
                JOIN dictionaries.boarding_passes bp ON bp.id = ec.boarding_pass_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                ORDER BY COALESCE(ps.provided_at, ec.checked_at) DESC
                LIMIT 40
                """;
        return jdbc.query(sql, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("ts");
            String rawType = rs.getString("service_type");
            ServiceType st = switch (rawType == null ? "" : rawType) {
                case "hotel" -> ServiceType.HOTEL;
                case "transfer" -> ServiceType.TRANSFER;
                default -> ServiceType.BAGGAGE;
            };
            String status = rs.getString("status");
            JournalEvent ev = "provided".equals(status)
                    ? JournalEvent.SERVICE_REDEEMED
                    : ("cancelled".equals(status) ? JournalEvent.SERVICE_CANCELLED : JournalEvent.SERVICE_ISSUED);
            String verb = "provided".equals(status) ? "Услуга оказана" : ("cancelled".equals(status) ? "Услуга снята" : "Услуга назначена");
            return new JournalEntry(
                    "DB-SRV-" + rs.getLong("id"),
                    ts == null ? LocalDateTime.now() : ts.toLocalDateTime(),
                    ev,
                    null,
                    "DB-SRV-" + rs.getLong("id"),
                    st,
                    "FL-" + rs.getLong("flight_id"),
                    rs.getString("flight_number"),
                    "postgresql",
                    verb + " (" + rawType + ") · " + rs.getString("full_name"));
        });
    }

    private List<JournalEntry> loadBoardingPassesFromDb() {
        String sql = """
                SELECT bp.id, bp.flight_id, f.flight_number, p.full_name,
                       COALESCE(bp.seat_number, '—') AS seat,
                       COALESCE(bp.dcs_provider, 'dcs') AS provider,
                       (bp.scanned_at AT TIME ZONE 'UTC') AS ts
                FROM dictionaries.boarding_passes bp
                JOIN data.flights f ON f.id = bp.flight_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                ORDER BY bp.id DESC
                LIMIT 30
                """;
        return jdbc.query(sql, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("ts");
            return new JournalEntry(
                    "DB-BP-" + rs.getLong("id"),
                    ts == null ? LocalDateTime.now() : ts.toLocalDateTime(),
                    JournalEvent.CASE_CREATED,
                    null,
                    null,
                    null,
                    "FL-" + rs.getLong("flight_id"),
                    rs.getString("flight_number"),
                    rs.getString("provider"),
                    "Посадочный талон · " + rs.getString("full_name") + " · место " + rs.getString("seat"));
        });
    }
}
