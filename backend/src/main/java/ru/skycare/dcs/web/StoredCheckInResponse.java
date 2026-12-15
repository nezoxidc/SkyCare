package ru.skycare.dcs.web;

import java.time.LocalDate;
import java.time.LocalDateTime;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.StoredCheckIn;

public record StoredCheckInResponse(
        long id,
        String eventId,
        long flightId,
        long passengerId,
        String flightNumber,
        LocalDate flightDate,
        String origin,
        String destination,
        String surname,
        String givenName,
        String fullName,
        String citizenship,
        String documentType,
        String documentNumber,
        String phone,
        String pnr,
        String seat,
        String compartment,
        String barcode,
        DcsProvider provider,
        LocalDateTime checkedInAt,
        LocalDateTime receivedAt
) {
    public static StoredCheckInResponse from(StoredCheckIn c) {
        String fullName = (c.givenName() == null || c.givenName().isBlank())
                ? c.surname()
                : (c.surname() + " " + c.givenName()).trim();
        return new StoredCheckInResponse(
                c.id(), c.eventId(), c.flightId(), c.passengerId(),
                c.flightNumber(), c.flightDate(), c.origin(), c.destination(),
                c.surname(), c.givenName(), fullName, c.citizenship(), c.documentType(), c.documentNumber(),
                c.phone(), c.pnr(), c.seat(), c.compartment(), c.barcode(), c.provider(),
                c.checkedInAt(), c.receivedAt());
    }
}
