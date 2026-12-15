package ru.skycare.dcs.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Рейс из расписания авиакомпании / DCS. */
public record IngestFlight(
        String flightNumber,
        String carrier,
        LocalDate flightDate,
        String origin,
        String destination,
        LocalDateTime scheduledDeparture,
        LocalDateTime actualDeparture,
        String aircraftType,
        int capacity,
        String status
) {}
