package ru.skycare.report.domain;

import java.util.List;

/** Снимок реальных партнёрских данных из схем data и dictionaries PostgreSQL. */
public record OperationsSnapshot(
        List<HotelInfo> hotels,
        List<HotelBookingInfo> hotelBookings,
        List<TransferInfo> transfers,
        List<TransferPassengerInfo> transferPassengers,
        List<StorageCellInfo> storageCells,
        List<StorageBookingInfo> storageBookings,
        int eligibilityChecksTotal,
        int servicesPlanned,
        int servicesProvided,
        int servicesCancelled
) {
    public record HotelInfo(long id, String name, String address, String city, String phone, String partnerName, int activeBookings) {}
    public record HotelBookingInfo(long id, String hotelName, String passengerName, String checkInDate, String checkOutDate, String status) {}
    public record TransferInfo(long id, String departureLocation, String arrivalLocation, String departureTime, String vehicleNumber, int capacity, String status, int assignedCount) {}
    public record TransferPassengerInfo(long id, long transferId, String vehicleNumber, String route, String passengerName, String status) {}
    public record StorageCellInfo(long id, String cellNumber, String location, double maxWeightKg, String status, boolean occupied, String occupantName, String baggageTag) {}
    public record StorageBookingInfo(long id, String cellNumber, String baggageTag, String baggageType, String passengerName, String status, String checkedInAt) {}

    public static OperationsSnapshot empty() {
        return new OperationsSnapshot(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), 0, 0, 0, 0);
    }
}
