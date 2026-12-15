package ru.skycare.flight.infra;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

public class InMemoryFlightRepository implements FlightRepository {
    private final Map<String, Flight> byId = new LinkedHashMap<>();
    private final AtomicLong seq = new AtomicLong(2000);

    @Override
    public synchronized Optional<Flight> findById(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    @Override
    public synchronized Optional<Flight> findByNumberAndDate(String carrier, String flightNumber, LocalDate date) {
        return byId.values().stream()
                .filter(f -> (carrier == null || carrier.isBlank() || f.carrier().equalsIgnoreCase(carrier))
                        && f.flightNumber().equalsIgnoreCase(flightNumber)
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

    @Override
    public synchronized Flight upsert(Flight flight) {
        Optional<Flight> existing = findByNumberAndDate(null, flight.flightNumber(), flight.flightDate());
        String id = existing.map(Flight::id)
                .orElseGet(() -> (flight.id() != null && !flight.id().isBlank()) ? flight.id() : "FL-" + seq.incrementAndGet());
        Flight saved = new Flight(id, flight.carrier(), flight.flightNumber(), flight.flightDate(),
                flight.origin(), flight.destination(), flight.scheduledDeparture());
        if (flight.actualDeparture() != null) {
            saved.applyDelay(flight.actualDeparture(), flight.delaySource());
        }
        byId.put(id, saved);
        return saved;
    }

    @Override
    public synchronized int upsertBatch(List<Flight> flights) {
        int count = 0;
        for (Flight f : flights) {
            upsert(f);
            count++;
        }
        return count;
    }
}
