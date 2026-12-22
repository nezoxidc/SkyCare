package ru.skycare.report.infra;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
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
 * Читает реальные акты выданных услуг из 9-табличной схемы PostgreSQL
 * (dictionaries.hotels, data.transfers, data.baggage, data.passes) и объединяет их
 * с живыми каталогами партнёров из PartnerEmulatorClient.
 * При недоступности эмулятора (503 / таймаут) безопасно откатывается к сводке по актам в БД.
 */
public class JdbcOperationsRepository implements OperationsRepository {
    private static final Logger log = LoggerFactory.getLogger(JdbcOperationsRepository.class);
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
        Optional<HotelsCatalog> remoteHotels = safeFetchHotels();
        Optional<TransfersCatalog> remoteTransfers = safeFetchTransfers();
        Optional<BaggageCatalog> remoteBaggage = safeFetchBaggageCells();

        List<HotelInfo> hotels = remoteHotels
                .map(JdbcOperationsRepository::mapRemoteHotels)
                .orElseGet(this::summarizeHotelsFromDb);

        List<HotelStayInfo> dbHotelStays = jdbc.query("""
                SELECT h.pass_id, h.name AS hotel_name, p.full_name,
                       COALESCE(h.hotel_check_in::text, '') AS ci,
                       COALESCE(h.hotel_check_out::text, '') AS co,
                       h.hotel_status
                FROM dictionaries.hotels h
                JOIN data.passes p ON p.id = h.pass_id
                ORDER BY h.id DESC
                LIMIT 50
                """, (rs, n) -> new HotelStayInfo(
                rs.getLong("pass_id"), rs.getString("hotel_name"), rs.getString("full_name"),
                rs.getString("ci"), rs.getString("co"), rs.getString("hotel_status")));

        List<TransferInfo> transfers = remoteTransfers
                .map(JdbcOperationsRepository::mapRemoteTransfers)
                .orElseGet(this::summarizeTransfersFromDb);

        List<TransferRideInfo> dbTransferRides = jdbc.query("""
                SELECT t.pass_id, t.id AS transfer_id,
                       COALESCE(t.vehicle_number, '—') AS vehicle_number,
                       t.departure_location || ' → ' || t.arrival_location AS route,
                       p.full_name, t.transfer_status
                FROM data.transfers t
                JOIN data.passes p ON p.id = t.pass_id
                ORDER BY t.id DESC
                LIMIT 50
                """, (rs, n) -> new TransferRideInfo(
                rs.getLong("pass_id"), rs.getLong("transfer_id"), rs.getString("vehicle_number"),
                rs.getString("route"), rs.getString("full_name"), rs.getString("transfer_status")));

        List<CellInfo> cells = remoteBaggage
                .map(JdbcOperationsRepository::mapRemoteCells)
                .orElseGet(List::of);

        List<BaggageItemInfo> dbBaggageItems = jdbc.query("""
                SELECT b.id, '—' AS cell_number,
                       b.tag_number, b.baggage_type, p.full_name,
                       b.status, b.storage_status,
                       (b.checked_in_at AT TIME ZONE 'Europe/Moscow') AS ts
                FROM data.baggage b
                JOIN data.passes p ON p.id = b.pass_id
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

        List<HotelStayInfo> hotelStays = mergeHotelStays(dbHotelStays, remoteHotels);
        List<TransferRideInfo> transferRides = mergeTransferRides(dbTransferRides, remoteTransfers);
        List<BaggageItemInfo> baggageItems = mergeBaggageItems(dbBaggageItems, remoteBaggage);

        Integer scanned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM data.passes WHERE scanned_at IS NOT NULL", Integer.class);
        Integer planned = jdbc.queryForObject(
                """
                SELECT (SELECT COUNT(*) FROM dictionaries.hotels WHERE hotel_status = 'booked')
                     + (SELECT COUNT(*) FROM data.transfers WHERE transfer_status = 'assigned')
                     + (SELECT COUNT(*) FROM data.baggage WHERE storage_status = 'stored')
                """, Integer.class);
        Integer provided = jdbc.queryForObject(
                """
                SELECT (SELECT COUNT(*) FROM dictionaries.hotels WHERE hotel_status IN ('checked_in', 'checked_out'))
                     + (SELECT COUNT(*) FROM data.transfers WHERE transfer_status IN ('boarded', 'completed'))
                     + (SELECT COUNT(*) FROM data.baggage WHERE storage_status = 'returned')
                """, Integer.class);
        Integer cancelled = jdbc.queryForObject(
                """
                SELECT (SELECT COUNT(*) FROM dictionaries.hotels WHERE hotel_status = 'cancelled')
                     + (SELECT COUNT(*) FROM data.transfers WHERE transfer_status = 'cancelled')
                """, Integer.class);

        return new OperationsSnapshot(
                hotels, hotelStays, transfers, transferRides, cells, baggageItems,
                scanned == null ? 0 : scanned,
                planned == null ? 0 : planned,
                provided == null ? 0 : provided,
                cancelled == null ? 0 : cancelled);
    }

    // ------------------------------------------------------------------ Safe Partner Emulator fetches

    private Optional<HotelsCatalog> safeFetchHotels() {
        if (!partnerClient.isEnabled()) return Optional.empty();
        try {
            return partnerClient.fetchHotels();
        } catch (Exception ex) {
            log.warn("Partner hotels catalog unavailable, falling back to DB acts: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private Optional<TransfersCatalog> safeFetchTransfers() {
        if (!partnerClient.isEnabled()) return Optional.empty();
        try {
            return partnerClient.fetchTransfers();
        } catch (Exception ex) {
            log.warn("Partner transfers catalog unavailable, falling back to DB acts: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private Optional<BaggageCatalog> safeFetchBaggageCells() {
        if (!partnerClient.isEnabled()) return Optional.empty();
        try {
            return partnerClient.fetchBaggageCells();
        } catch (Exception ex) {
            log.warn("Partner baggage catalog unavailable, returning empty cell list: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------------ DB fallback catalog summaries

    private List<HotelInfo> summarizeHotelsFromDb() {
        return jdbc.query("""
                SELECT MIN(h.id) AS id,
                       h.name,
                       MAX(h.address) AS address,
                       h.city,
                       COALESCE(MAX(h.airport_iata), '') AS airport_iata,
                       MAX(h.total_rooms) AS total_rooms,
                       COUNT(*) FILTER (WHERE h.hotel_status IN ('booked', 'checked_in'))::int AS occupied_rooms,
                       GREATEST(0, MAX(h.total_rooms) - COUNT(*) FILTER (WHERE h.hotel_status IN ('booked', 'checked_in')))::int AS free_rooms,
                       COALESCE(MAX(h.contact_phone), '') AS phone,
                       COALESCE(MAX(h.partner_name), '') AS partner_name
                FROM dictionaries.hotels h
                GROUP BY h.name, h.city
                ORDER BY MIN(h.id)
                """, (rs, n) -> new HotelInfo(
                rs.getLong("id"), rs.getString("name"), rs.getString("address"),
                rs.getString("city"), rs.getString("airport_iata"),
                rs.getInt("total_rooms"), rs.getInt("occupied_rooms"), rs.getInt("free_rooms"),
                rs.getString("phone"), rs.getString("partner_name")));
    }

    private List<TransferInfo> summarizeTransfersFromDb() {
        return jdbc.query("""
                SELECT MIN(t.id) AS id,
                       COALESCE(MAX(t.airport_iata), '') AS airport_iata,
                       t.direction,
                       t.departure_location,
                       t.arrival_location,
                       (MIN(t.departure_time) AT TIME ZONE 'Europe/Moscow') AS dep_ts,
                       COALESCE(t.vehicle_number, '—') AS vehicle_number,
                       MAX(t.capacity) AS capacity,
                       MAX(t.status) AS status,
                       COUNT(*) FILTER (WHERE t.transfer_status IN ('assigned', 'boarded'))::int AS assigned_passengers,
                       GREATEST(0, MAX(t.capacity) - COUNT(*) FILTER (WHERE t.transfer_status IN ('assigned', 'boarded')))::int AS free_seats
                FROM data.transfers t
                GROUP BY t.direction, t.departure_location, t.arrival_location, COALESCE(t.vehicle_number, '—')
                ORDER BY MIN(t.id)
                """, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("dep_ts");
            String dep = ts == null ? "" : ts.toLocalDateTime().toString().replace('T', ' ').substring(0, 16);
            return new TransferInfo(
                    rs.getLong("id"), rs.getString("airport_iata"), rs.getString("direction"),
                    rs.getString("departure_location"), rs.getString("arrival_location"),
                    dep, rs.getString("vehicle_number"), rs.getInt("capacity"),
                    rs.getString("status"), rs.getInt("assigned_passengers"), rs.getInt("free_seats"));
        });
    }

    // ------------------------------------------------------------------ Remote catalog mapping & merges

    private static List<HotelInfo> mapRemoteHotels(HotelsCatalog catalog) {
        List<HotelInfo> out = new ArrayList<>(catalog.hotels().size());
        for (RemoteHotel r : catalog.hotels()) {
            if (r.name() == null || r.name().isBlank()) continue;
            out.add(new HotelInfo(
                    r.id(), r.name().trim(), nonBlank(r.address(), "—"), nonBlank(r.city(), "Москва"),
                    nonBlank(r.airportIata(), ""), Math.max(1, r.totalRooms()),
                    Math.max(0, r.occupiedRooms()), Math.max(0, r.freeRooms()),
                    nonBlank(r.contactPhone(), ""), nonBlank(r.partnerName(), "")));
        }
        return out;
    }

    private static List<TransferInfo> mapRemoteTransfers(TransfersCatalog catalog) {
        List<TransferInfo> out = new ArrayList<>(catalog.transfers().size());
        for (RemoteTransfer r : catalog.transfers()) {
            out.add(new TransferInfo(
                    r.id(), nonBlank(r.airportIata(), ""), nonBlank(r.direction(), "to_hotel"),
                    nonBlank(r.departureLocation(), "Аэропорт"), nonBlank(r.arrivalLocation(), "Отель"),
                    formatShortTime(r.departureTime()), nonBlank(r.vehicleNumber(), "—"),
                    Math.max(1, r.capacity()), normalizeTransferStatus(r.status()),
                    Math.max(0, r.assignedCount()), Math.max(0, r.freeSeats())));
        }
        return out;
    }

    private static List<CellInfo> mapRemoteCells(BaggageCatalog catalog) {
        List<CellInfo> out = new ArrayList<>(catalog.cells().size());
        for (RemoteBaggageCell r : catalog.cells()) {
            if (r.cellNumber() == null || r.cellNumber().isBlank()) continue;
            String status = normalizeCellStatus(r.status());
            String tag = nonBlankOrNull(r.baggageTag());
            boolean occupied = "occupied".equals(status) || tag != null;
            out.add(new CellInfo(
                    r.id(), r.cellNumber().trim(), nonBlank(r.airportIata(), ""),
                    nonBlank(r.location(), "Камера хранения"), r.maxWeightKg() > 0 ? r.maxWeightKg() : 30.0,
                    status, occupied, occupied ? nonBlankOrNull(r.occupantName()) : null, occupied ? tag : null));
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

    private static List<BaggageItemInfo> mergeBaggageItems(List<BaggageItemInfo> dbItems,
                                                           Optional<BaggageCatalog> remoteOpt) {
        if (remoteOpt.isEmpty() || remoteOpt.get().storedItems().isEmpty()) return dbItems;

        List<BaggageItemInfo> out = new ArrayList<>(dbItems);
        Set<String> seenTags = new HashSet<>();
        Set<String> seenStorageRefs = new HashSet<>();
        for (BaggageItemInfo b : dbItems) {
            if (b.baggageTag() != null && !b.baggageTag().isBlank()) {
                seenTags.add(norm(b.baggageTag()));
            }
        }

        // Enrich DB rows with live emulator cell numbers when storageId matches DB tag suffix
        for (int i = 0; i < out.size(); i++) {
            BaggageItemInfo item = out.get(i);
            String tagNorm = norm(item.baggageTag());
            for (RemoteStoredBaggage s : remoteOpt.get().storedItems()) {
                String stId = norm(s.storageId());
                if (!stId.isEmpty() && tagNorm.endsWith("-" + stId)) {
                    seenStorageRefs.add(stId);
                    if ("—".equals(item.cellNumber()) && s.cellNumber() != null && !s.cellNumber().isBlank()) {
                        out.set(i, new BaggageItemInfo(
                                item.id(), s.cellNumber().trim(), item.baggageTag(),
                                item.baggageType(), item.passengerName(), item.status(),
                                item.storageStatus(), item.checkedInAt()));
                    }
                    break;
                }
            }
        }

        long seq = 0L;
        for (RemoteStoredBaggage s : remoteOpt.get().storedItems()) {
            String tagNorm = norm(s.baggageTag());
            String stId = norm(s.storageId());
            if ((!tagNorm.isEmpty() && seenTags.contains(tagNorm))
                    || (!stId.isEmpty() && seenStorageRefs.contains(stId))) {
                continue;
            }
            if (!tagNorm.isEmpty()) seenTags.add(tagNorm);
            if (!stId.isEmpty()) seenStorageRefs.add(stId);
            out.add(new BaggageItemInfo(
                    --seq, nonBlank(s.cellNumber(), "—"), nonBlank(s.baggageTag(), s.storageId()),
                    nonBlank(s.baggageType(), "checked"), nonBlank(s.passengerName(), "—"),
                    "registered", nonBlank(s.status(), "stored"), formatShortTime(s.checkedInAt())));
        }
        return out;
    }

    // ------------------------------------------------------------------ Helpers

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
}
