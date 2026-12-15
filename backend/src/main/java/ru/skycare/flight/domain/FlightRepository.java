package ru.skycare.flight.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface FlightRepository {
    Optional<Flight> findById(String id);

    Optional<Flight> findByNumberAndDate(String carrier, String flightNumber, LocalDate date);

    List<Flight> findAll();

    void save(Flight flight);
}
