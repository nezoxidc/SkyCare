package ru.skycare.report.domain;

import java.util.List;

/** Снимок партнёрских каталогов и реальных актов услуг из 9-табличной схемы PostgreSQL (dictionaries + data). */
public record OperationsSnapshot(
        List<HotelInfo> hotels,
        List<HotelStayInfo> hotelStays,
        List<TransferInfo> transfers,
        List<TransferRideInfo> transferRides,
        List<CellInfo> cells,
        List<BaggageItemInfo> baggageItems,
        int scannedPassesTotal,
        int servicesPlanned,
        int servicesProvided,
        int servicesCancelled
) {
    public record HotelInfo(
            long id,
            String name,
            String address,
            String city,
            String airportIata,
            int totalRooms,
            int occupiedRooms,
            int freeRooms,
            String phone,
            String partnerName) {}

    public record HotelStayInfo(
            long passId,
            String hotelName,
            String passengerName,
            String checkInDate,
            String checkOutDate,
            String status) {}

    public record TransferInfo(
            long id,
            String airportIata,
            String direction,
            String departureLocation,
            String arrivalLocation,
            String departureTime,
            String vehicleNumber,
            int capacity,
            String status,
            int assignedCount,
            int freeSeats) {}

    public record TransferRideInfo(
            long passId,
            long transferId,
            String vehicleNumber,
            String route,
            String passengerName,
            String status) {}

    public record CellInfo(
            long id,
            String cellNumber,
            String airportIata,
            String location,
            double maxWeightKg,
            String status,
            boolean occupied,
            String occupantName,
            String baggageTag) {}

    public record BaggageItemInfo(
            long id,
            String cellNumber,
            String baggageTag,
            String baggageType,
            String passengerName,
            String status,
            String storageStatus,
            String checkedInAt) {}

    public static OperationsSnapshot empty() {
        return new OperationsSnapshot(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), 0, 0, 0, 0);
    }
}
