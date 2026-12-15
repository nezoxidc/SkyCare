package ru.skycare.partner.client.application;

import java.util.List;
import java.util.Optional;

/**
 * Порт взаимодействия с внешними партнёрскими API (отели, трансферы, камера хранения).
 * Когда базовый URL не задан, клиент выключен ({@link #isEnabled()} == false),
 * и приложение использует локальные/in-memory провайдеры без сетевых вызовов.
 */
public interface PartnerEmulatorClient {

    boolean isEnabled();

    PartnerCallResult<HotelBookingResponse> bookHotel(HotelBookingRequest request);

    boolean cancelHotelBooking(String bookingId);

    PartnerCallResult<TransferAssignmentResponse> assignTransfer(TransferAssignmentRequest request);

    boolean cancelTransferAssignment(String assignmentId);

    PartnerCallResult<BaggageStoreResponse> storeBaggage(BaggageStoreRequest request);

    boolean releaseBaggage(String storageId);

    Optional<HotelsCatalog> fetchHotels();

    Optional<TransfersCatalog> fetchTransfers();

    Optional<BaggageCatalog> fetchBaggageCells();

    /** Отключённый клиент-заглушка для автономных unit-тестов без внешней сети. */
    static PartnerEmulatorClient disabled() {
        return DisabledPartnerEmulatorClient.INSTANCE;
    }

    // ------------------------------------------------------------------ DTO контракта партнёров

    record HotelBookingRequest(
            String airportIata,
            String passengerName,
            String flightNumber,
            String pnr,
            String checkIn,
            String checkOut) {}

    record HotelBookingResponse(
            String bookingId,
            String hotelId,
            String hotelName,
            String address,
            String city,
            String checkIn,
            String checkOut,
            String status) {}

    record RemoteHotel(
            long id,
            String rawId,
            String name,
            String address,
            String city,
            String airportIata,
            int totalRooms,
            int occupiedRooms,
            int freeRooms,
            String contactPhone,
            String contactEmail,
            String partnerName,
            boolean active) {}

    record RemoteHotelBooking(
            String bookingId,
            long hotelId,
            String hotelName,
            String passengerName,
            String flightNumber,
            String pnr,
            String checkIn,
            String checkOut,
            String status) {}

    record HotelsCatalog(
            boolean simulateUnavailable,
            List<RemoteHotel> hotels,
            List<RemoteHotelBooking> bookings) {}

    record TransferAssignmentRequest(
            String airportIata,
            String direction,
            String passengerName,
            String flightNumber,
            String pnr) {}

    record TransferAssignmentResponse(
            String assignmentId,
            String transferId,
            String vehicleNumber,
            String departureLocation,
            String arrivalLocation,
            String departureTime,
            String direction,
            String status) {}

    record RemoteTransfer(
            long id,
            String rawId,
            String airportIata,
            String direction,
            String departureLocation,
            String arrivalLocation,
            String departureTime,
            String vehicleNumber,
            int capacity,
            int assignedCount,
            int freeSeats,
            String status) {}

    record RemoteTransferAssignment(
            String assignmentId,
            long transferId,
            String vehicleNumber,
            String route,
            String passengerName,
            String flightNumber,
            String pnr,
            String status) {}

    record TransfersCatalog(
            boolean simulateUnavailable,
            List<RemoteTransfer> transfers,
            List<RemoteTransferAssignment> assignments) {}

    record BaggageStoreRequest(
            String airportIata,
            String passengerName,
            String flightNumber,
            String pnr,
            double weightKg,
            String baggageType) {}

    record BaggageStoreResponse(
            String storageId,
            String cellId,
            String cellNumber,
            String location,
            String baggageTag,
            String status) {}

    record RemoteBaggageCell(
            long id,
            String rawId,
            String cellNumber,
            String airportIata,
            String location,
            double maxWeightKg,
            String status,
            String occupantName,
            String baggageTag) {}

    record RemoteStoredBaggage(
            String storageId,
            long cellId,
            String cellNumber,
            String location,
            String baggageTag,
            double weightKg,
            String baggageType,
            String passengerName,
            String flightNumber,
            String pnr,
            String status,
            String checkedInAt) {}

    record BaggageCatalog(
            boolean simulateUnavailable,
            List<RemoteBaggageCell> cells,
            List<RemoteStoredBaggage> storedItems) {}
}

enum DisabledPartnerEmulatorClient implements PartnerEmulatorClient {
    INSTANCE;

    @Override
    public boolean isEnabled() { return false; }

    @Override
    public PartnerCallResult<HotelBookingResponse> bookHotel(HotelBookingRequest request) {
        return PartnerCallResult.unavailable("Partner client disabled");
    }

    @Override
    public boolean cancelHotelBooking(String bookingId) { return false; }

    @Override
    public PartnerCallResult<TransferAssignmentResponse> assignTransfer(TransferAssignmentRequest request) {
        return PartnerCallResult.unavailable("Partner client disabled");
    }

    @Override
    public boolean cancelTransferAssignment(String assignmentId) { return false; }

    @Override
    public PartnerCallResult<BaggageStoreResponse> storeBaggage(BaggageStoreRequest request) {
        return PartnerCallResult.unavailable("Partner client disabled");
    }

    @Override
    public boolean releaseBaggage(String storageId) { return false; }

    @Override
    public Optional<HotelsCatalog> fetchHotels() { return Optional.empty(); }

    @Override
    public Optional<TransfersCatalog> fetchTransfers() { return Optional.empty(); }

    @Override
    public Optional<BaggageCatalog> fetchBaggageCells() { return Optional.empty(); }
}
