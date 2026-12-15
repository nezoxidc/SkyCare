package ru.skycare.report.infra;

import java.sql.Timestamp;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.report.domain.OperationsRepository;
import ru.skycare.report.domain.OperationsSnapshot;
import ru.skycare.report.domain.OperationsSnapshot.HotelBookingInfo;
import ru.skycare.report.domain.OperationsSnapshot.HotelInfo;
import ru.skycare.report.domain.OperationsSnapshot.StorageBookingInfo;
import ru.skycare.report.domain.OperationsSnapshot.StorageCellInfo;
import ru.skycare.report.domain.OperationsSnapshot.TransferInfo;
import ru.skycare.report.domain.OperationsSnapshot.TransferPassengerInfo;

/** Читает реальное состояние партнёрских таблиц из схем data и dictionaries PostgreSQL. */
public class JdbcOperationsRepository implements OperationsRepository {
    private final JdbcTemplate jdbc;

    public JdbcOperationsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public OperationsSnapshot snapshot() {
        List<HotelInfo> hotels = jdbc.query("""
                SELECT h.id, h.name, h.address, h.city, COALESCE(h.contact_phone, '') AS phone,
                       COALESCE(h.partner_name, '') AS partner_name,
                       (SELECT COUNT(*) FROM dictionaries.hotel_bookings hb
                        WHERE hb.hotel_id = h.id AND hb.status IN ('booked', 'checked_in')) AS active_cnt
                FROM data.hotels h
                ORDER BY h.id
                """, (rs, n) -> new HotelInfo(
                rs.getLong("id"), rs.getString("name"), rs.getString("address"),
                rs.getString("city"), rs.getString("phone"), rs.getString("partner_name"),
                rs.getInt("active_cnt")));

        List<HotelBookingInfo> hotelBookings = jdbc.query("""
                SELECT hb.id, h.name AS hotel_name, p.full_name,
                       hb.check_in_date::text AS ci, hb.check_out_date::text AS co, hb.status
                FROM dictionaries.hotel_bookings hb
                JOIN data.hotels h ON h.id = hb.hotel_id
                JOIN data.passengers p ON p.id = hb.passenger_id
                ORDER BY hb.id DESC
                LIMIT 50
                """, (rs, n) -> new HotelBookingInfo(
                rs.getLong("id"), rs.getString("hotel_name"), rs.getString("full_name"),
                rs.getString("ci"), rs.getString("co"), rs.getString("status")));

        List<TransferInfo> transfers = jdbc.query("""
                SELECT t.id, t.departure_location, t.arrival_location,
                       (t.departure_time AT TIME ZONE 'UTC') AS dep_ts,
                       COALESCE(t.vehicle_number, '—') AS vehicle_number,
                       t.capacity, t.status,
                       (SELECT COUNT(*) FROM dictionaries.transfer_passengers tp
                        WHERE tp.transfer_id = t.id AND tp.status <> 'cancelled') AS assigned_cnt
                FROM data.transfers t
                ORDER BY t.id
                """, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("dep_ts");
            String dep = ts == null ? "" : ts.toLocalDateTime().toString().replace('T', ' ').substring(0, 16);
            return new TransferInfo(
                    rs.getLong("id"), rs.getString("departure_location"), rs.getString("arrival_location"),
                    dep, rs.getString("vehicle_number"), rs.getInt("capacity"),
                    rs.getString("status"), rs.getInt("assigned_cnt"));
        });

        List<TransferPassengerInfo> transferPassengers = jdbc.query("""
                SELECT tp.id, tp.transfer_id, COALESCE(t.vehicle_number, '—') AS vehicle_number,
                       t.departure_location || ' → ' || t.arrival_location AS route,
                       p.full_name, tp.status
                FROM dictionaries.transfer_passengers tp
                JOIN data.transfers t ON t.id = tp.transfer_id
                JOIN data.passengers p ON p.id = tp.passenger_id
                ORDER BY tp.id DESC
                LIMIT 50
                """, (rs, n) -> new TransferPassengerInfo(
                rs.getLong("id"), rs.getLong("transfer_id"), rs.getString("vehicle_number"),
                rs.getString("route"), rs.getString("full_name"), rs.getString("status")));

        List<StorageCellInfo> storageCells = jdbc.query("""
                SELECT sc.id, sc.cell_number, sc.location, sc.max_weight_kg, sc.status,
                       act.baggage_tag_number, act.full_name
                FROM dictionaries.storage_cells sc
                LEFT JOIN LATERAL (
                    SELECT b.baggage_tag_number, p.full_name
                    FROM dictionaries.storage_bookings sb
                    JOIN data.baggage b ON b.id = sb.baggage_id
                    JOIN dictionaries.boarding_passes bp ON bp.id = b.boarding_pass_id
                    JOIN data.passengers p ON p.id = bp.passenger_id
                    WHERE sb.storage_cell_id = sc.id AND sb.status = 'active'
                    ORDER BY sb.id DESC
                    LIMIT 1
                ) act ON TRUE
                ORDER BY sc.id
                """, (rs, n) -> {
            String tag = rs.getString("baggage_tag_number");
            return new StorageCellInfo(
                    rs.getLong("id"), rs.getString("cell_number"), rs.getString("location"),
                    rs.getDouble("max_weight_kg"), rs.getString("status"),
                    tag != null, rs.getString("full_name"), tag);
        });

        List<StorageBookingInfo> storageBookings = jdbc.query("""
                SELECT sb.id, sc.cell_number, b.baggage_tag_number, b.baggage_type,
                       p.full_name, sb.status, (sb.checked_in_at AT TIME ZONE 'UTC') AS ts
                FROM dictionaries.storage_bookings sb
                JOIN dictionaries.storage_cells sc ON sc.id = sb.storage_cell_id
                JOIN data.baggage b ON b.id = sb.baggage_id
                JOIN dictionaries.boarding_passes bp ON bp.id = b.boarding_pass_id
                JOIN data.passengers p ON p.id = bp.passenger_id
                ORDER BY sb.id DESC
                LIMIT 50
                """, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("ts");
            String at = ts == null ? "" : ts.toLocalDateTime().toString().replace('T', ' ').substring(0, 16);
            return new StorageBookingInfo(
                    rs.getLong("id"), rs.getString("cell_number"), rs.getString("baggage_tag_number"),
                    rs.getString("baggage_type"), rs.getString("full_name"), rs.getString("status"), at);
        });

        Integer checks = jdbc.queryForObject("SELECT COUNT(*) FROM dictionaries.eligibility_checks", Integer.class);
        Integer planned = jdbc.queryForObject("SELECT COUNT(*) FROM dictionaries.provided_services WHERE status = 'planned'", Integer.class);
        Integer provided = jdbc.queryForObject("SELECT COUNT(*) FROM dictionaries.provided_services WHERE status = 'provided'", Integer.class);
        Integer cancelled = jdbc.queryForObject("SELECT COUNT(*) FROM dictionaries.provided_services WHERE status = 'cancelled'", Integer.class);

        return new OperationsSnapshot(
                hotels, hotelBookings, transfers, transferPassengers, storageCells, storageBookings,
                checks == null ? 0 : checks,
                planned == null ? 0 : planned,
                provided == null ? 0 : provided,
                cancelled == null ? 0 : cancelled);
    }
}
