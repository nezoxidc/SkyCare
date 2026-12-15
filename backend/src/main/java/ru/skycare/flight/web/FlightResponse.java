package ru.skycare.flight.web;

import java.time.LocalDate;
import java.time.LocalDateTime;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightStatus;

public record FlightResponse(String id, String carrier, String flightNumber, LocalDate flightDate, String origin,
                             String destination, LocalDateTime scheduledDeparture, LocalDateTime actualDeparture,
                             int delayMinutes, FlightStatus status, DelaySource delaySource, int casesCount) {

    static FlightResponse from(Flight f, int casesCount) {
        return new FlightResponse(f.id(), f.carrier(), f.flightNumber(), f.flightDate(), f.origin(),
                f.destination(), f.scheduledDeparture(), f.actualDeparture(), f.delayMinutes(), f.status(),
                f.delaySource(), casesCount);
    }
}
