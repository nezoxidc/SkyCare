package ru.skycare.flight.infra;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import ru.skycare.common.time.MoscowTime;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

public class InMemoryFlightRepository implements FlightRepository {
    public static final int DEFAULT_WINDOW_HOURS = 48;

    private final Clock clock;
    private final int windowHours;
    private final Map<String, Flight> byId = new LinkedHashMap<>();
    private final AtomicLong seq = new AtomicLong(2000);

    public InMemoryFlightRepository() {
        this(MoscowTime.systemClock(), DEFAULT_WINDOW_HOURS);
    }

    public InMemoryFlightRepository(Clock clock) {
        this(clock, DEFAULT_WINDOW_HOURS);
    }

    public InMemoryFlightRepository(Clock clock, int windowHours) {
        this.clock = clock == null ? MoscowTime.systemClock() : clock;
        this.windowHours = Math.max(1, windowHours);
    }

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
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime horizon = now.plusHours(windowHours);
        return byId.values().stream()
                .filter(f -> {
                    LocalDateTime dep = f.effectiveDeparture();
                    return dep != null && dep.isAfter(now) && !dep.isAfter(horizon);
                })
                .toList();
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
            saved.applyDelay(flight.actualDeparture(), flight.delaySource(), flight.delayReason());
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

    @Override
    public synchronized List<String> deleteDepartedBefore(LocalDateTime cutoff) {
        if (cutoff == null) {
            return List.of();
        }
        List<String> removed = new ArrayList<>();
        Iterator<Map.Entry<String, Flight>> it = byId.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Flight> entry = it.next();
            LocalDateTime dep = entry.getValue().effectiveDeparture();
            if (dep != null && !dep.isAfter(cutoff)) {
                removed.add(entry.getKey());
                it.remove();
            }
        }
        return removed;
    }
}
