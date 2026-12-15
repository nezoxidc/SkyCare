package ru.skycare.partner.hotel.web;

import java.time.LocalDate;
import ru.skycare.partner.hotel.domain.QuotaSnapshot;

public record QuotaResponse(String hotelId, LocalDate date, int total, int booked, int available) {

    static QuotaResponse from(String hotelId, LocalDate date, QuotaSnapshot q) {
        return new QuotaResponse(hotelId, date, q.total(), q.booked(), q.available());
    }
}
