package ru.skycare.report.infra;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import ru.skycare.partner.client.application.PartnerEmulatorClient;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteBaggageCell;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteHotel;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteHotelBooking;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteStoredBaggage;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteTransfer;
import ru.skycare.partner.client.application.PartnerEmulatorClient.RemoteTransferAssignment;
import ru.skycare.report.domain.OperationsRepository;
import ru.skycare.report.domain.OperationsSnapshot;
import ru.skycare.report.domain.OperationsSnapshot.BaggageItemInfo;
import ru.skycare.report.domain.OperationsSnapshot.CellInfo;
import ru.skycare.report.domain.OperationsSnapshot.HotelInfo;
import ru.skycare.report.domain.OperationsSnapshot.HotelStayInfo;
import ru.skycare.report.domain.OperationsSnapshot.TransferInfo;
import ru.skycare.report.domain.OperationsSnapshot.TransferRideInfo;

/**
 * In-memory реализация операционного снимка (для тестов и профиля без PostgreSQL).
 * Если подключён внешний PartnerEmulatorClient, забирает живой каталог партнёров по HTTP.
 */
public class InMemoryOperationsRepository implements OperationsRepository {
    private final PartnerEmulatorClient partnerClient;

    public InMemoryOperationsRepository() {
        this(PartnerEmulatorClient.disabled());
    }

    public InMemoryOperationsRepository(PartnerEmulatorClient partnerClient) {
        this.partnerClient = partnerClient == null ? PartnerEmulatorClient.disabled() : partnerClient;
    }

    @Override
    public OperationsSnapshot snapshot() {
        if (!partnerClient.isEnabled()) {
            return OperationsSnapshot.empty();
        }

        List<HotelInfo> hotels = new ArrayList<>();
        List<HotelStayInfo> hotelStays = new ArrayList<>();
        partnerClient.fetchHotels().ifPresent(cat -> {
            for (RemoteHotel h : cat.hotels()) {
                hotels.add(new HotelInfo(
                        h.id(), nonBlank(h.name(), "—"), nonBlank(h.address(), "—"),
                        nonBlank(h.city(), ""), nonBlank(h.airportIata(), ""),
                        Math.max(1, h.totalRooms()), Math.max(0, h.occupiedRooms()), Math.max(0, h.freeRooms()),
                        nonBlank(h.contactPhone(), ""), nonBlank(h.partnerName(), "")));
            }
            long seq = 0L;
            for (RemoteHotelBooking b : cat.bookings()) {
                hotelStays.add(new HotelStayInfo(
                        ++seq, nonBlank(b.hotelName(), "—"), nonBlank(b.passengerName(), "—"),
                        nonBlank(b.checkIn(), ""), nonBlank(b.checkOut(), ""), nonBlank(b.status(), "booked")));
            }
        });

        List<TransferInfo> transfers = new ArrayList<>();
        List<TransferRideInfo> transferRides = new ArrayList<>();
        partnerClient.fetchTransfers().ifPresent(cat -> {
            for (RemoteTransfer t : cat.transfers()) {
                transfers.add(new TransferInfo(
                        t.id(), nonBlank(t.airportIata(), ""), nonBlank(t.direction(), "to_hotel"),
                        nonBlank(t.departureLocation(), ""), nonBlank(t.arrivalLocation(), ""),
                        formatShortTime(t.departureTime()), nonBlank(t.vehicleNumber(), "—"),
                        Math.max(1, t.capacity()), nonBlank(t.status(), "scheduled"),
                        Math.max(0, t.assignedCount()), Math.max(0, t.freeSeats())));
            }
            long seq = 0L;
            for (RemoteTransferAssignment a : cat.assignments()) {
                transferRides.add(new TransferRideInfo(
                        ++seq, a.transferId(), nonBlank(a.vehicleNumber(), "—"),
                        nonBlank(a.route(), ""), nonBlank(a.passengerName(), "—"), nonBlank(a.status(), "assigned")));
            }
        });

        List<CellInfo> cells = new ArrayList<>();
        List<BaggageItemInfo> baggageItems = new ArrayList<>();
        partnerClient.fetchBaggageCells().ifPresent(cat -> {
            for (RemoteBaggageCell c : cat.cells()) {
                String status = normalizeCellStatus(c.status());
                boolean occupied = "occupied".equals(status)
                        || (c.baggageTag() != null && !c.baggageTag().isBlank());
                cells.add(new CellInfo(
                        c.id(), nonBlank(c.cellNumber(), "—"), nonBlank(c.airportIata(), ""),
                        nonBlank(c.location(), ""), c.maxWeightKg() > 0 ? c.maxWeightKg() : 30.0,
                        status, occupied, nonBlankOrNull(c.occupantName()), nonBlankOrNull(c.baggageTag())));
            }
            long seq = 0L;
            for (RemoteStoredBaggage s : cat.storedItems()) {
                baggageItems.add(new BaggageItemInfo(
                        ++seq, nonBlank(s.cellNumber(), "—"), nonBlank(s.baggageTag(), s.storageId()),
                        nonBlank(s.baggageType(), "checked"), nonBlank(s.passengerName(), "—"),
                        "registered", nonBlank(s.status(), "stored"), formatShortTime(s.checkedInAt())));
            }
        });

        int planned = (int) (hotelStays.stream().filter(s -> "booked".equalsIgnoreCase(s.status())).count()
                + transferRides.stream().filter(r -> "assigned".equalsIgnoreCase(r.status())).count()
                + baggageItems.stream().filter(b -> "stored".equalsIgnoreCase(b.storageStatus())).count());
        int cancelled = (int) (hotelStays.stream().filter(s -> "cancelled".equalsIgnoreCase(s.status())).count()
                + transferRides.stream().filter(r -> "cancelled".equalsIgnoreCase(r.status())).count());

        return new OperationsSnapshot(hotels, hotelStays, transfers, transferRides, cells, baggageItems,
                0, planned, 0, cancelled);
    }

    private static String normalizeCellStatus(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "occupied", "busy" -> "occupied";
            case "maintenance" -> "maintenance";
            default -> "available";
        };
    }

    private static String formatShortTime(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String s = raw.trim().replace('T', ' ');
        return s.length() >= 16 ? s.substring(0, 16) : s;
    }

    private static String nonBlank(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }

    private static String nonBlankOrNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
