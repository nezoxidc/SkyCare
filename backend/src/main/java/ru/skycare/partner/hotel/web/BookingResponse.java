package ru.skycare.partner.hotel.web;

import java.time.LocalDateTime;
import ru.skycare.caseflow.domain.ServiceStatus;
import ru.skycare.partner.hotel.application.Booking;

public record BookingResponse(String serviceId, String reference, ServiceStatus status, String surname,
                              String flightNumber, LocalDateTime issuedAt) {

    static BookingResponse from(Booking b) {
        return new BookingResponse(b.serviceId(), b.reference(), b.status(), b.surname(), b.flightNumber(),
                b.issuedAt());
    }
}
