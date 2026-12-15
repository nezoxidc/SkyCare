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
 * из 10-табличной схемы PostgreSQL (data.delays, data.passes, data.baggage).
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
        merged.addAll(loadPassesAndServicesFromDb());
        merged.addAll(loadBaggageFromDb());

        return merged.stream()
                .filter(e -> flightId == null || flightId.equals(e.flightId()))
                .filter(e -> serviceType == null || serviceType == e.serviceType())
                .sorted(Comparator.comparing(JournalEntry::timestamp, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(Math.max(1, limit))
                .toList();
    }

    private List<JournalEntry> loadDelaysFromDb() {
        String sql = """
                SELECT d.id, d.flight_id, f.flight_number, d.delay_minutes,
                       d.reason,
                       (d.recorded_at AT TIME ZONE 'UTC') AS ts,
                       COALESCE(u.full_name, 'airline') AS actor,
                       (d.new_departure_time AT TIME ZONE 'UTC') AS new_dep
                FROM data.delays d
                JOIN data.flights f ON f.id = d.flight_id
                LEFT JOIN dictionaries.users u ON u.id = d.recorded_by
                ORDER BY d.recorded_at DESC, d.id DESC
                LIMIT 30
                """;
        return jdbc.query(sql, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("ts");
            Timestamp newDep = rs.getTimestamp("new_dep");
            String depStr = newDep == null ? "" : " · вылет " + newDep.toLocalDateTime().toLocalTime().toString().substring(0, 5);
            String reason = rs.getString("reason");
            String reasonStr = (reason == null || reason.isBlank()) ? "" : " (" + reason + ")";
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
                    "Задержка рейса " + rs.getString("flight_number") + " +" + rs.getInt("delay_minutes") + " мин" + depStr + reasonStr);
        });
    }

    private List<JournalEntry> loadPassesAndServicesFromDb() {
        String sql = """
                SELECT p.id, p.flight_id, f.flight_number, p.full_name,
                       COALESCE(p.seat_number, '—') AS seat,
                       (p.scanned_at AT TIME ZONE 'UTC') AS scanned_ts,
                       (f.scheduled_departure AT TIME ZONE 'UTC') AS sched_ts,
                       p.hotel_id, p.hotel_status, COALESCE(h.name, '') AS hotel_name,
                       p.transfer_id, p.transfer_status, COALESCE(t.vehicle_number, '—') AS vehicle_number
                FROM data.passes p
                JOIN data.flights f ON f.id = p.flight_id
                LEFT JOIN dictionaries.hotels h ON h.id = p.hotel_id
                LEFT JOIN data.transfers t ON t.id = p.transfer_id
                WHERE p.scanned_at IS NOT NULL OR p.hotel_id IS NOT NULL OR p.transfer_id IS NOT NULL
                ORDER BY COALESCE(p.scanned_at, f.scheduled_departure) DESC, p.id DESC
                LIMIT 40
                """;
        List<JournalEntry> out = new ArrayList<>();
        jdbc.query(sql, rs -> {
            long passId = rs.getLong("id");
            String flId = "FL-" + rs.getLong("flight_id");
            String flNum = rs.getString("flight_number");
            String fullName = rs.getString("full_name");
            String seat = rs.getString("seat");
            Timestamp scannedTs = rs.getTimestamp("scanned_ts");
            Timestamp schedTs = rs.getTimestamp("sched_ts");
            LocalDateTime baseTs = scannedTs != null
                    ? scannedTs.toLocalDateTime()
                    : (schedTs != null ? schedTs.toLocalDateTime() : LocalDateTime.now());

            if (scannedTs != null) {
                out.add(new JournalEntry(
                        "DB-PASS-" + passId,
                        scannedTs.toLocalDateTime(),
                        JournalEvent.CASE_CREATED,
                        null,
                        null,
                        null,
                        flId,
                        flNum,
                        "terminal",
                        "Сканирование посадочного · " + fullName + " · место " + seat));
            }

            if (rs.getObject("hotel_id") != null) {
                String hs = rs.getString("hotel_status");
                JournalEvent ev = switch (hs == null ? "" : hs) {
                    case "checked_in" -> JournalEvent.SERVICE_REDEEMED;
                    case "checked_out" -> JournalEvent.SERVICE_COMPLETED;
                    case "cancelled" -> JournalEvent.SERVICE_CANCELLED;
                    default -> JournalEvent.SERVICE_ISSUED;
                };
                String verb = switch (hs == null ? "" : hs) {
                    case "checked_in" -> "Заселение в отель";
                    case "checked_out" -> "Выезд из отеля";
                    case "cancelled" -> "Бронь отеля снята";
                    default -> "Назначен отель";
                };
                out.add(new JournalEntry(
                        "DB-HTL-" + passId,
                        baseTs,
                        ev,
                        null,
                        "DB-HTL-" + passId,
                        ServiceType.HOTEL,
                        flId,
                        flNum,
                        "postgresql",
                        verb + " (" + rs.getString("hotel_name") + ") · " + fullName));
            }

            if (rs.getObject("transfer_id") != null) {
                String tsStatus = rs.getString("transfer_status");
                JournalEvent ev = switch (tsStatus == null ? "" : tsStatus) {
                    case "boarded" -> JournalEvent.SERVICE_REDEEMED;
                    case "completed" -> JournalEvent.SERVICE_COMPLETED;
                    case "cancelled" -> JournalEvent.SERVICE_CANCELLED;
                    default -> JournalEvent.SERVICE_ISSUED;
                };
                String verb = switch (tsStatus == null ? "" : tsStatus) {
                    case "boarded" -> "Посадка на трансфер";
                    case "completed" -> "Трансфер завершён";
                    case "cancelled" -> "Трансфер отменён";
                    default -> "Назначен трансфер";
                };
                out.add(new JournalEntry(
                        "DB-TRN-" + passId,
                        baseTs,
                        ev,
                        null,
                        "DB-TRN-" + passId,
                        ServiceType.TRANSFER,
                        flId,
                        flNum,
                        "postgresql",
                        verb + " (" + rs.getString("vehicle_number") + ") · " + fullName));
            }
        });
        return out;
    }

    private List<JournalEntry> loadBaggageFromDb() {
        String sql = """
                SELECT b.id, b.tag_number, b.storage_status,
                       (COALESCE(b.checked_out_at, b.checked_in_at, p.scanned_at, f.scheduled_departure) AT TIME ZONE 'UTC') AS ts,
                       p.flight_id, f.flight_number, p.full_name,
                       COALESCE(c.cell_number, '—') AS cell_number
                FROM data.baggage b
                JOIN data.passes p ON p.id = b.pass_id
                JOIN data.flights f ON f.id = p.flight_id
                LEFT JOIN dictionaries.cells c ON c.id = b.cell_id
                WHERE b.storage_status <> 'not_stored'
                ORDER BY COALESCE(b.checked_out_at, b.checked_in_at) DESC NULLS LAST, b.id DESC
                LIMIT 30
                """;
        return jdbc.query(sql, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("ts");
            String st = rs.getString("storage_status");
            JournalEvent ev = "returned".equals(st) ? JournalEvent.SERVICE_COMPLETED : JournalEvent.SERVICE_ISSUED;
            String verb = "returned".equals(st) ? "Багаж выдан" : "Багаж принят в ячейку " + rs.getString("cell_number");
            return new JournalEntry(
                    "DB-BAG-" + rs.getLong("id"),
                    ts == null ? LocalDateTime.now() : ts.toLocalDateTime(),
                    ev,
                    null,
                    "DB-BAG-" + rs.getLong("id"),
                    ServiceType.BAGGAGE,
                    "FL-" + rs.getLong("flight_id"),
                    rs.getString("flight_number"),
                    "postgresql",
                    verb + " (" + rs.getString("tag_number") + ") · " + rs.getString("full_name"));
        });
    }
}
