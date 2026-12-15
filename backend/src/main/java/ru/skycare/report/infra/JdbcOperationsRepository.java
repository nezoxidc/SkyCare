package ru.skycare.report.infra;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.skycare.partner.client.application.PartnerEmulatorClient;
import ru.skycare.partner.client.application.PartnerEmulatorClient.BaggageCatalog;
import ru.skycare.partner.client.application.PartnerEmulatorClient.HotelsCatalog;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteBaggageCell;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteHotel;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteHotelBooking;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteStoredBaggage;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteTransfer;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteTransferAssignment;
import ru.skycare.partner.client.application.PartnerEmulatorClient.TransfersCatalog;
import ru.skycare.report.domain.OperationsRepository;
import ru.skycare.report.domain.OperationsSnapshot;
import ru.skycare.report.domain.OperationsSnapshot.BaggageItemInfo;
import ru.skycare.report.domain.OperationsSnapshot.CellInfo;
import ru.skycare.report.domain.OperationsSnapshot.HotelInfo;
import ru.skycare.report.domain.OperationsSnapshot.HotelStayInfo;
import ru.skycare.report.domain.OperationsSnapshot.TransferInfo;
import ru.skycare.report.domain.OperationsSnapshot.TransferRideInfo;

/**
 * Читает реальное состояние партнёрских ресурсов и выданных услуг из 10-табличной схемы PostgreSQL.
 * При включённом внешнем API партнёров предварительно синхронизирует синтетические отели, трансферы
 * и ячейки в таблицы dictionaries.hotels, data.transfers и dictionaries.cells и объединяет живое состояние
 * партнёров с данными БД. При недоступности эмулятора (503 / таймаут) безопасно возвращает данные из БД.
 */
public class JdbcOperationsRepository implements OperationsRepository {
    private static final Logger log = LoggerFactory.getLogger(JdbcOperationsRepository.class);
    private static final Pattern IATA_PATTERN = Pattern.compile("^[A-Z]{3}$");
    private static final Set<String> VALID_TRANSFER_STATUSES = Set.of(
            "scheduled", "boarding", "departed", "completed", "cancelled");

    private final JdbcTemplate jdbc;
    private final PartnerEmulatorClient partnerClient;

    public JdbcOperationsRepository(JdbcTemplate jdbc) {
        this(jdbc, PartnerEmulatorClient.disabled());
    }

    public JdbcOperationsRepository(JdbcTemplate jdbc, PartnerEmulatorClient partnerClient) {
        this.jdbc = jdbc;
        this.partnerClient = partnerClient == null ? PartnerEmulatorClient.disabled() : partnerClient;
    }

    @Override
    public OperationsSnapshot snapshot() {
        Optional<HotelsCatalog> remoteHotels = Optional.empty();
        Optional<TransfersCatalog> remoteTransfers = Optional.empty();
        Optional<BaggageCatalog> remoteBaggage = Optional.empty();

        if (partnerClient.isEnabled()) {
            remoteHotels = partnerClient.fetchHotels();
            remoteHotels.ifPresent(this::syncHotelsToDb);

            remoteTransfers = partnerClient.fetchTransfers();
            remoteTransfers.ifPresent(this::syncTransfersToDb);

            remoteBaggage = partnerClient.fetchBaggageCells();
            remoteBaggage.ifPresent(this::syncCellsToDb);
        }

        List<HotelInfo> dbHotels = jdbc.query("""
                SELECT h.id, h.name, h.address, h.city,
                       COALESCE(h.airport_iata, '') AS airport_iata,
                       v.total_rooms, v.occupied_rooms, v.free_rooms,
                       COALESCE(h.contact_phone, '') AS phone,
                       COALESCE(h.partner_name, '') AS partner_name
                FROM dictionaries.hotels h
                JOIN data.v_hotel_occupancy v ON v.id = h.id
                ORDER BY h.id
                """, (rs, n) -> new HotelInfo(
                rs.getLong("id"), rs.getString("name"), rs.getString("address"),
                rs.getString("city"), rs.getString("airport_iata"),
                rs.getInt("total_rooms"), rs.getInt("occupied_rooms"), rs.getInt("free_rooms"),
                rs.getString("phone"), rs.getString("partner_name")));

        List<HotelStayInfo> dbHotelStays = jdbc.query("""
                SELECT p.id AS pass_id, h.name AS hotel_name, p.full_name,
                       COALESCE(p.hotel_check_in::text, '') AS ci,
                       COALESCE(p.hotel_check_out::text, '') AS co,
                       p.hotel_status
                FROM data.passes p
                JOIN dictionaries.hotels h ON h.id = p.hotel_id
                WHERE p.hotel_id IS NOT NULL
                ORDER BY p.id DESC
                LIMIT 50
                """, (rs, n) -> new HotelStayInfo(
                rs.getLong("pass_id"), rs.getString("hotel_name"), rs.getString("full_name"),
                rs.getString("ci"), rs.getString("co"), rs.getString("hotel_status")));

        List<TransferInfo> dbTransfers = jdbc.query("""
                SELECT v.id,
                       COALESCE(v.airport_iata, '') AS airport_iata,
                       v.direction,
                       v.departure_location, v.arrival_location,
                       (v.departure_time AT TIME ZONE 'UTC') AS dep_ts,
                       COALESCE(v.vehicle_number, '—') AS vehicle_number,
                       v.capacity, v.status,
                       v.assigned_passengers, v.free_seats
                FROM data.v_transfer_occupancy v
                ORDER BY v.id
                """, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("dep_ts");
            String dep = ts == null ? "" : ts.toLocalDateTime().toString().replace('T', ' ').substring(0, 16);
            return new TransferInfo(
                    rs.getLong("id"), rs.getString("airport_iata"), rs.getString("direction"),
                    rs.getString("departure_location"), rs.getString("arrival_location"),
                    dep, rs.getString("vehicle_number"), rs.getInt("capacity"),
                    rs.getString("status"), rs.getInt("assigned_passengers"), rs.getInt("free_seats"));
        });

        List<TransferRideInfo> dbTransferRides = jdbc.query("""
                SELECT p.id AS pass_id, p.transfer_id,
                       COALESCE(t.vehicle_number, '—') AS vehicle_number,
                       t.departure_location || ' → ' || t.arrival_location AS route,
                       p.full_name, p.transfer_status
                FROM data.passes p
                JOIN data.transfers t ON t.id = p.transfer_id
                WHERE p.transfer_id IS NOT NULL
                ORDER BY p.id DESC
                LIMIT 50
                """, (rs, n) -> new TransferRideInfo(
                rs.getLong("pass_id"), rs.getLong("transfer_id"), rs.getString("vehicle_number"),
                rs.getString("route"), rs.getString("full_name"), rs.getString("transfer_status")));

        List<CellInfo> dbCells = jdbc.query("""
                SELECT c.id, c.cell_number, COALESCE(c.airport_iata, '') AS airport_iata,
                       c.location, c.max_weight_kg, c.status,
                       act.tag_number, act.full_name
                FROM dictionaries.cells c
                LEFT JOIN LATERAL (
                    SELECT b.tag_number, p.full_name
                    FROM data.baggage b
                    JOIN data.passes p ON p.id = b.pass_id
                    WHERE b.cell_id = c.id AND b.storage_status = 'stored'
                    ORDER BY b.id DESC
                    LIMIT 1
                ) act ON TRUE
                ORDER BY c.id
                """, (rs, n) -> {
            String tag = rs.getString("tag_number");
            String status = rs.getString("status");
            return new CellInfo(
                    rs.getLong("id"), rs.getString("cell_number"), rs.getString("airport_iata"),
                    rs.getString("location"), rs.getDouble("max_weight_kg"), status,
                    tag != null || "occupied".equals(status),
                    rs.getString("full_name"), tag);
        });

        List<BaggageItemInfo> dbBaggageItems = jdbc.query("""
                SELECT b.id, COALESCE(c.cell_number, '—') AS cell_number,
                       b.tag_number, b.baggage_type, p.full_name,
                       b.status, b.storage_status,
                       (b.checked_in_at AT TIME ZONE 'UTC') AS ts
                FROM data.baggage b
                JOIN data.passes p ON p.id = b.pass_id
                LEFT JOIN dictionaries.cells c ON c.id = b.cell_id
                ORDER BY b.id DESC
                LIMIT 50
                """, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("ts");
            String at = ts == null ? "" : ts.toLocalDateTime().toString().replace('T', ' ').substring(0, 16);
            return new BaggageItemInfo(
                    rs.getLong("id"), rs.getString("cell_number"), rs.getString("tag_number"),
                    rs.getString("baggage_type"), rs.getString("full_name"),
                    rs.getString("status"), rs.getString("storage_status"), at);
        });

        List<HotelInfo> hotels = mergeHotels(dbHotels, remoteHotels);
        List<HotelStayInfo> hotelStays = mergeHotelStays(dbHotelStays, remoteHotels);
        List<TransferInfo> transfers = mergeTransfers(dbTransfers, remoteTransfers);
        List<TransferRideInfo> transferRides = mergeTransferRides(dbTransferRides, remoteTransfers);
        List<CellInfo> cells = mergeCells(dbCells, remoteBaggage);
        List<BaggageItemInfo> baggageItems = mergeBaggageItems(dbBaggageItems, remoteBaggage);

        Integer scanned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM data.passes WHERE scanned_at IS NOT NULL", Integer.class);
        Integer planned = jdbc.queryForObject(
                """
                SELECT (SELECT COUNT(*) FROM data.passes WHERE hotel_status = 'booked')
                     + (SELECT COUNT(*) FROM data.passes WHERE transfer_status = 'assigned')
                     + (SELECT COUNT(*) FROM data.baggage WHERE storage_status = 'stored')
                """, Integer.class);
        Integer provided = jdbc.queryForObject(
                """
                SELECT (SELECT COUNT(*) FROM data.passes WHERE hotel_status IN ('checked_in', 'checked_out'))
                     + (SELECT COUNT(*) FROM data.passes WHERE transfer_status IN ('boarded', 'completed'))
                     + (SELECT COUNT(*) FROM data.baggage WHERE storage_status = 'returned')
                """, Integer.class);
        Integer cancelled = jdbc.queryForObject(
                """
                SELECT (SELECT COUNT(*) FROM data.passes WHERE hotel_status = 'cancelled')
                     + (SELECT COUNT(*) FROM data.passes WHERE transfer_status = 'cancelled')
                """, Integer.class);

        return new OperationsSnapshot(
                hotels, hotelStays, transfers, transferRides, cells, baggageItems,
                scanned == null ? 0 : scanned,
                planned == null ? 0 : planned,
                provided == null ? 0 : provided,
                cancelled == null ? 0 : cancelled);
    }

    // ------------------------------------------------------------------ PostgreSQL catalog sync

    private void syncHotelsToDb(HotelsCatalog catalog) {
        for (RemoteHotel h : catalog.hotels()) {
            if (h.name() == null || h.name().isBlank()) continue;
            try {
                String name = truncate(h.name().trim(), 200);
                String address = truncate(nonBlank(h.address(), "—"), 300);
                String city = truncate(nonBlank(h.city(), "Москва"), 120);
                String iata = validIataOrNull(h.airportIata());
                int totalRooms = Math.max(1, h.totalRooms());
                String phone = truncateOrNull(h.contactPhone(), 40);
                String email = truncateOrNull(h.contactEmail(), 160);
                String partner = truncateOrNull(h.partnerName(), 200);

                jdbc.update("""
                        INSERT INTO dictionaries.hotels
                          (name, address, city, airport_iata, total_rooms, contact_phone, contact_email, partner_name)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (name, city) DO UPDATE SET
                          address = EXCLUDED.address,
                          airport_iata = COALESCE(EXCLUDED.airport_iata, dictionaries.hotels.airport_iata),
                          total_rooms = EXCLUDED.total_rooms,
                          contact_phone = COALESCE(EXCLUDED.contact_phone, dictionaries.hotels.contact_phone),
                          contact_email = COALESCE(EXCLUDED.contact_email, dictionaries.hotels.contact_email),
                          partner_name = COALESCE(EXCLUDED.partner_name, dictionaries.hotels.partner_name)
                        """, name, address, city, iata, totalRooms, phone, email, partner);
            } catch (Exception ex) {
                log.warn("Failed to sync synthetic hotel '{}' into dictionaries.hotels: {}", h.name(), ex.getMessage());
            }
        }
    }

    private void syncTransfersToDb(TransfersCatalog catalog) {
        for (RemoteTransfer t : catalog.transfers()) {
            try {
                String iata = validIataOrNull(t.airportIata());
                String direction = "to_airport".equalsIgnoreCase(nonBlank(t.direction(), "to_hotel"))
                        ? "to_airport" : "to_hotel";
                String depLoc = truncate(nonBlank(t.departureLocation(), "Аэропорт"), 200);
                String arrLoc = truncate(nonBlank(t.arrivalLocation(), "Отель"), 200);
                Timestamp depTs = parseTimestamp(t.departureTime());
                String vehicle = truncateOrNull(t.vehicleNumber(), 32);
                int capacity = Math.max(1, t.capacity());
                String status = normalizeTransferStatus(t.status());

                int updated;
                if (vehicle != null) {
                    updated = jdbc.update("""
                            UPDATE data.transfers
                               SET airport_iata = COALESCE(?, airport_iata),
                                   departure_location = ?,
                                   arrival_location = ?,
                                   departure_time = ?,
                                   capacity = ?,
                                   status = ?
                             WHERE vehicle_number = ? AND direction = ?
                            """, iata, depLoc, arrLoc, depTs, capacity, status, vehicle, direction);
                } else {
                    updated = jdbc.update("""
                            UPDATE data.transfers
                               SET departure_time = ?,
                                   capacity = ?,
                                   status = ?
                             WHERE COALESCE(airport_iata, '') = COALESCE(?, '')
                               AND direction = ?
                               AND departure_location = ?
                               AND arrival_location = ?
                            """, depTs, capacity, status, iata, direction, depLoc, arrLoc);
                }
                if (updated == 0) {
                    jdbc.update("""
                            INSERT INTO data.transfers
                              (airport_iata, direction, departure_location, arrival_location,
                               departure_time, vehicle_number, capacity, status)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                            """, iata, direction, depLoc, arrLoc, depTs, vehicle, capacity, status);
                }
            } catch (Exception ex) {
                log.warn("Failed to sync synthetic transfer '{}' into data.transfers: {}",
                        t.vehicleNumber(), ex.getMessage());
            }
        }
    }

    private void syncCellsToDb(BaggageCatalog catalog) {
        for (RemoteBaggageCell c : catalog.cells()) {
            if (c.cellNumber() == null || c.cellNumber().isBlank()) continue;
            try {
                String cellNum = truncate(c.cellNumber().trim(), 32);
                String iata = validIataOrNull(c.airportIata());
                String location = truncate(nonBlank(c.location(), "Камера хранения"), 200);
                double maxWeight = c.maxWeightKg() > 0 ? c.maxWeightKg() : 30.0;
                String status = normalizeCellStatus(c.status());

                int updated = 0;
                if (iata != null) {
                    updated = jdbc.update("""
                            UPDATE dictionaries.cells
                               SET location = ?,
                                   max_weight_kg = ?,
                                   status = ?
                             WHERE cell_number = ? AND airport_iata = ?
                            """, location, maxWeight, status, cellNum, iata);
                }
                if (updated == 0) {
                    jdbc.update("""
                            INSERT INTO dictionaries.cells
                              (cell_number, airport_iata, location, max_weight_kg, status)
                            VALUES (?, ?, ?, ?, ?)
                            ON CONFLICT (location, cell_number) DO UPDATE SET
                              airport_iata = COALESCE(EXCLUDED.airport_iata, dictionaries.cells.airport_iata),
                              max_weight_kg = EXCLUDED.max_weight_kg,
                              status = EXCLUDED.status
                            """, cellNum, iata, location, maxWeight, status);
                }
            } catch (Exception ex) {
                log.warn("Failed to sync synthetic cell '{}' into dictionaries.cells: {}",
                        c.cellNumber(), ex.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------ Merge live emulator + DB state

    private static List<HotelInfo> mergeHotels(List<HotelInfo> dbHotels, Optional<HotelsCatalog> remoteOpt) {
        if (remoteOpt.isEmpty()) return dbHotels;

        Map<String, RemoteHotel> byNameCity = new HashMap<>();
        Map<String, RemoteHotel> byName = new HashMap<>();
        for (RemoteHotel r : remoteOpt.get().hotels()) {
            if (r.name() == null || r.name().isBlank()) continue;
            byNameCity.put(key(r.name(), nonBlank(r.city(), "Москва")), r);
            byName.putIfAbsent(norm(r.name()), r);
        }

        List<HotelInfo> out = new ArrayList<>(dbHotels.size());
        Set<RemoteHotel> matched = new HashSet<>();
        for (HotelInfo h : dbHotels) {
            RemoteHotel r = byNameCity.get(key(h.name(), h.city()));
            if (r == null) r = byName.get(norm(h.name()));
            if (r != null) {
                matched.add(r);
                int total = Math.max(1, r.totalRooms());
                int occupied = Math.max(0, r.occupiedRooms());
                int free = Math.max(0, r.freeRooms());
                out.add(new HotelInfo(
                        h.id(), h.name(), h.address(), h.city(),
                        nonBlank(r.airportIata(), h.airportIata()),
                        total, occupied, free,
                        nonBlank(r.contactPhone(), h.phone()),
                        nonBlank(r.partnerName(), h.partnerName())));
            } else {
                out.add(h);
            }
        }
        for (RemoteHotel r : remoteOpt.get().hotels()) {
            if (matched.contains(r) || r.name() == null || r.name().isBlank()) continue;
            out.add(new HotelInfo(
                    r.id(), r.name(), nonBlank(r.address(), "—"), nonBlank(r.city(), "Москва"),
                    nonBlank(r.airportIata(), ""), Math.max(1, r.totalRooms()),
                    Math.max(0, r.occupiedRooms()), Math.max(0, r.freeRooms()),
                    nonBlank(r.contactPhone(), ""), nonBlank(r.partnerName(), "")));
        }
        return out;
    }

    private static List<HotelStayInfo> mergeHotelStays(List<HotelStayInfo> dbStays, Optional<HotelsCatalog> remoteOpt) {
        if (remoteOpt.isEmpty() || remoteOpt.get().bookings().isEmpty()) return dbStays;

        List<HotelStayInfo> out = new ArrayList<>(dbStays);
        Set<String> seen = new HashSet<>();
        for (HotelStayInfo s : dbStays) {
            seen.add(key(s.hotelName(), s.passengerName()));
        }
        for (RemoteHotelBooking b : remoteOpt.get().bookings()) {
            String k = key(b.hotelName(), b.passengerName());
            if (seen.add(k)) {
                out.add(new HotelStayInfo(
                        0L, nonBlank(b.hotelName(), "—"), nonBlank(b.passengerName(), "—"),
                        nonBlank(b.checkIn(), ""), nonBlank(b.checkOut(), ""),
                        nonBlank(b.status(), "booked")));
            }
        }
        return out;
    }

    private static List<TransferInfo> mergeTransfers(List<TransferInfo> dbTransfers, Optional<TransfersCatalog> remoteOpt) {
        if (remoteOpt.isEmpty()) return dbTransfers;

        Map<String, RemoteTransfer> byVehDir = new HashMap<>();
        for (RemoteTransfer r : remoteOpt.get().transfers()) {
            String dir = "to_airport".equalsIgnoreCase(nonBlank(r.direction(), "to_hotel"))
                    ? "to_airport" : "to_hotel";
            if (r.vehicleNumber() != null && !r.vehicleNumber().isBlank()) {
                byVehDir.put(key(r.vehicleNumber(), dir), r);
            }
        }

        List<TransferInfo> out = new ArrayList<>(dbTransfers.size());
        Set<RemoteTransfer> matched = new HashSet<>();
        for (TransferInfo t : dbTransfers) {
            RemoteTransfer r = byVehDir.get(key(t.vehicleNumber(), t.direction()));
            if (r != null) {
                matched.add(r);
                out.add(new TransferInfo(
                        t.id(), nonBlank(r.airportIata(), t.airportIata()), t.direction(),
                        t.departureLocation(), t.arrivalLocation(), t.departureTime(), t.vehicleNumber(),
                        Math.max(1, r.capacity()), normalizeTransferStatus(r.status()),
                        Math.max(0, r.assignedCount()), Math.max(0, r.freeSeats())));
            } else {
                out.add(t);
            }
        }
        for (RemoteTransfer r : remoteOpt.get().transfers()) {
            if (matched.contains(r)) continue;
            out.add(new TransferInfo(
                    r.id(), nonBlank(r.airportIata(), ""), nonBlank(r.direction(), "to_hotel"),
                    nonBlank(r.departureLocation(), "Аэропорт"), nonBlank(r.arrivalLocation(), "Отель"),
                    formatShortTime(r.departureTime()), nonBlank(r.vehicleNumber(), "—"),
                    Math.max(1, r.capacity()), normalizeTransferStatus(r.status()),
                    Math.max(0, r.assignedCount()), Math.max(0, r.freeSeats())));
        }
        return out;
    }

    private static List<TransferRideInfo> mergeTransferRides(List<TransferRideInfo> dbRides,
                                                             Optional<TransfersCatalog> remoteOpt) {
        if (remoteOpt.isEmpty() || remoteOpt.get().assignments().isEmpty()) return dbRides;

        List<TransferRideInfo> out = new ArrayList<>(dbRides);
        Set<String> seen = new HashSet<>();
        for (TransferRideInfo r : dbRides) {
            seen.add(key(r.vehicleNumber(), r.passengerName()));
        }
        for (RemoteTransferAssignment a : remoteOpt.get().assignments()) {
            String k = key(a.vehicleNumber(), a.passengerName());
            if (seen.add(k)) {
                out.add(new TransferRideInfo(
                        0L, a.transferId(), nonBlank(a.vehicleNumber(), "—"),
                        nonBlank(a.route(), "Аэропорт → Отель"), nonBlank(a.passengerName(), "—"),
                        nonBlank(a.status(), "assigned")));
            }
        }
        return out;
    }

    private static List<CellInfo> mergeCells(List<CellInfo> dbCells, Optional<BaggageCatalog> remoteOpt) {
        if (remoteOpt.isEmpty()) return dbCells;

        Map<String, RemoteBaggageCell> byLocNum = new HashMap<>();
        Map<String, RemoteBaggageCell> byNum = new HashMap<>();
        for (RemoteBaggageCell c : remoteOpt.get().cells()) {
            if (c.cellNumber() == null || c.cellNumber().isBlank()) continue;
            byLocNum.put(key(nonBlank(c.location(), "Камера хранения"), c.cellNumber()), c);
            byNum.putIfAbsent(norm(c.cellNumber()), c);
        }

        List<CellInfo> out = new ArrayList<>(dbCells.size());
        Set<RemoteBaggageCell> matched = new HashSet<>();
        for (CellInfo c : dbCells) {
            RemoteBaggageCell r = byLocNum.get(key(c.location(), c.cellNumber()));
            if (r == null) r = byNum.get(norm(c.cellNumber()));
            if (r != null) {
                matched.add(r);
                String status = normalizeCellStatus(r.status());
                String tag = nonBlankOrNull(r.baggageTag()) != null ? r.baggageTag().trim() : c.baggageTag();
                String occupant = nonBlankOrNull(r.occupantName()) != null ? r.occupantName().trim() : c.occupantName();
                boolean occupied = "occupied".equals(status) || tag != null;
                out.add(new CellInfo(
                        c.id(), c.cellNumber(), nonBlank(r.airportIata(), c.airportIata()),
                        c.location(), r.maxWeightKg() > 0 ? r.maxWeightKg() : c.maxWeightKg(),
                        status, occupied, occupied ? occupant : null, occupied ? tag : null));
            } else {
                out.add(c);
            }
        }
        for (RemoteBaggageCell r : remoteOpt.get().cells()) {
            if (matched.contains(r) || r.cellNumber() == null || r.cellNumber().isBlank()) continue;
            String status = normalizeCellStatus(r.status());
            String tag = nonBlankOrNull(r.baggageTag());
            boolean occupied = "occupied".equals(status) || tag != null;
            out.add(new CellInfo(
                    r.id(), r.cellNumber().trim(), nonBlank(r.airportIata(), ""),
                    nonBlank(r.location(), "Камера хранения"), r.maxWeightKg() > 0 ? r.maxWeightKg() : 30.0,
                    status, occupied, nonBlankOrNull(r.occupantName()), tag));
        }
        return out;
    }

    private static List<BaggageItemInfo> mergeBaggageItems(List<BaggageItemInfo> dbItems,
                                                           Optional<BaggageCatalog> remoteOpt) {
        if (remoteOpt.isEmpty() || remoteOpt.get().storedItems().isEmpty()) return dbItems;

        List<BaggageItemInfo> out = new ArrayList<>(dbItems);
        Set<String> seenTags = new HashSet<>();
        Set<String> seenCellPax = new HashSet<>();
        for (BaggageItemInfo b : dbItems) {
            if (b.baggageTag() != null && !b.baggageTag().isBlank()) seenTags.add(norm(b.baggageTag()));
            seenCellPax.add(key(b.cellNumber(), b.passengerName()));
        }
        long seq = 0L;
        for (RemoteStoredBaggage s : remoteOpt.get().storedItems()) {
            String tagNorm = norm(s.baggageTag());
            String cellPax = key(s.cellNumber(), s.passengerName());
            if ((!tagNorm.isEmpty() && seenTags.contains(tagNorm)) || seenCellPax.contains(cellPax)) {
                continue;
            }
            if (!tagNorm.isEmpty()) seenTags.add(tagNorm);
            seenCellPax.add(cellPax);
            out.add(new BaggageItemInfo(
                    --seq, nonBlank(s.cellNumber(), "—"), nonBlank(s.baggageTag(), s.storageId()),
                    nonBlank(s.baggageType(), "checked"), nonBlank(s.passengerName(), "—"),
                    "registered", nonBlank(s.status(), "stored"), formatShortTime(s.checkedInAt())));
        }
        return out;
    }

    // ------------------------------------------------------------------ Helpers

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
        return Timestamp.from(Instant.now().plusSeconds(3600));
    }

    private static String formatShortTime(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String s = raw.trim().replace('T', ' ');
        return s.length() >= 16 ? s.substring(0, 16) : s;
    }

    private static String normalizeTransferStatus(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return VALID_TRANSFER_STATUSES.contains(s) ? s : "scheduled";
    }

    private static String normalizeCellStatus(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "occupied", "busy" -> "occupied";
            case "maintenance" -> "maintenance";
            default -> "available";
        };
    }

    private static String validIataOrNull(String raw) {
        if (raw == null) return null;
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return IATA_PATTERN.matcher(up).matches() ? up : null;
    }

    private static String key(String a, String b) {
        return norm(a) + "|" + norm(b);
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String nonBlank(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }

    private static String nonBlankOrNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String truncate(String s, int maxLen) {
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private static String truncateOrNull(String s, int maxLen) {
        if (s == null || s.isBlank()) return null;
        String trimmed = s.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
