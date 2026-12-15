package ru.skycare.flight.domain;

import java.time.LocalDate;

/** Необязательные условия списка рейсов; null = «не важно». */
public record FlightFilter(LocalDate date, FlightStatus status, String airport) {

    public static FlightFilter none() { return new FlightFilter(null, null, null); }

    public boolean matches(Flight f) {
        if (date != null && !f.flightDate().equals(date)) return false;
        if (status != null && f.status() != status) return false;
        return airport == null || airport.equalsIgnoreCase(f.origin()) || airport.equalsIgnoreCase(f.destination());
    }
}
