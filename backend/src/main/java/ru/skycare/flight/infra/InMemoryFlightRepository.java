package ru.skycare.flight.infra;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

public class InMemoryFlightRepository implements FlightRepository {
    private final Map<String, Flight> byId = new LinkedHashMap<>();

    @Override
    public synchronized Optional<Flight> findById(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    @Override
    public synchronized Optional<Flight> findByNumberAndDate(String carrier, String flightNumber, LocalDate date) {
        return byId.values().stream()
                .filter(f -> f.carrier().equalsIgnoreCase(carrier) && f.flightNumber().equalsIgnoreCase(flightNumber)
                        && f.flightDate().equals(date))
                .findFirst();
    }

    @Override
    public synchronized List<Flight> findAll() {
        return new ArrayList<>(byId.values());
    }

    @Override
    public synchronized void save(Flight flight) {
        byId.put(flight.id(), flight);
    }
}
