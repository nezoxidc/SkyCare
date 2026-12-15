package ru.skycare.partner.hotel.domain;

import java.time.LocalDate;

public final class HotelEvents {
    private HotelEvents() {}

    public record QuotaUpdated(String hotelId, LocalDate date, int total, String actor) {}
}
