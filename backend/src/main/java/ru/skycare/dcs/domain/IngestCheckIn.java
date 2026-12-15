package ru.skycare.dcs.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Факт регистрации пассажира на рейс (посадочный талон из потока DCS). */
public record IngestCheckIn(
        String eventId,
        String flightNumber,
        LocalDate flightDate,
        IngestFlight flight,
        IngestPassenger passenger,
        String pnr,
        String seat,
        String compartment,
        String sequenceNumber,
        String barcode,
        DcsProvider provider,
        LocalDateTime checkedInAt
) {}
