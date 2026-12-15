package ru.skycare.dcs.infra;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestFlight;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.domain.IngestStats;
import ru.skycare.dcs.domain.StoredCheckIn;

/** In-memory реализация IngestRepository для изолированных юнит- и мок-тестов без PostgreSQL. */
public class InMemoryIngestRepository implements IngestRepository {
    private final AtomicLong flightSeq = new AtomicLong(1);
    private final AtomicLong passengerSeq = new AtomicLong(1);
    private final AtomicLong checkInSeq = new AtomicLong(1);

    private final Map<String, Long> flightKeyToId = new ConcurrentHashMap<>();
    private final Map<Long, IngestFlight> flightsById = new ConcurrentHashMap<>();
    private final Map<String, Long> passengerDocToId = new ConcurrentHashMap<>();
    private final Map<Long, IngestPassenger> passengersById = new ConcurrentHashMap<>();

    private final Map<String, Long> eventIdIndex = new ConcurrentHashMap<>();
    private final Map<String, Long> flightPaxIndex = new ConcurrentHashMap<>();
    private final Map<Long, StoredCheckIn> checkInsById = new ConcurrentHashMap<>();

    @Override
    public synchronized long upsertFlight(IngestFlight f) {
        String key = norm(f.flightNumber()) + "|" + f.flightDate();
        long id = flightKeyToId.computeIfAbsent(key, k -> flightSeq.getAndIncrement());
        flightsById.put(id, f);
        return id;
    }

    @Override
    public int upsertFlightsBatch(List<IngestFlight> flights) {
        for (IngestFlight f : flights) upsertFlight(f);
        return flights.size();
    }

    @Override
    public synchronized long upsertPassenger(IngestPassenger p) {
        String key = norm(p.documentType()) + "|" + norm(p.documentNumber());
        long id = passengerDocToId.computeIfAbsent(key, k -> passengerSeq.getAndIncrement());
        passengersById.put(id, p);
        return id;
    }

    @Override
    public Optional<Long> findFlightId(String flightNumber, LocalDate flightDate) {
        return Optional.ofNullable(flightKeyToId.get(norm(flightNumber) + "|" + flightDate));
    }

    @Override
    public synchronized Optional<StoredCheckIn> insertCheckInIfAbsent(long flightId, long passengerId, IngestCheckIn c) {
        String fpKey = flightId + "|" + passengerId;
        if (eventIdIndex.containsKey(c.eventId()) || flightPaxIndex.containsKey(fpKey)) {
            return Optional.empty();
        }
        IngestFlight f = flightsById.get(flightId);
        IngestPassenger p = passengersById.get(passengerId);
        long id = checkInSeq.getAndIncrement();
        LocalDateTime now = LocalDateTime.now();
        StoredCheckIn stored = new StoredCheckIn(
                id, c.eventId(), flightId, passengerId,
                norm(f.flightNumber()), f.flightDate(), norm(f.origin()), norm(f.destination()),
                norm(p.surname()), norm(p.givenName()), norm(p.citizenship()),
                norm(p.documentType()), norm(p.documentNumber()),
                norm(c.pnr()), norm(c.seat()),
                c.compartment() == null ? "Y" : norm(c.compartment()),
                c.barcode(),
                c.provider() == null ? DcsProvider.S7_DCS : c.provider(),
                c.checkedInAt() == null ? now : c.checkedInAt(),
                now);
        eventIdIndex.put(c.eventId(), id);
        flightPaxIndex.put(fpKey, id);
        checkInsById.put(id, stored);
        return Optional.of(stored);
    }

    @Override
    public Optional<DcsPassenger> findCheckedInPassenger(String flightNumber, LocalDate flightDate,
                                                         String surname, String pnr) {
        String nf = norm(flightNumber), ns = norm(surname), np = norm(pnr);
        return checkInsById.values().stream()
                .filter(c -> c.flightNumber().equals(nf) && c.flightDate().equals(flightDate)
                        && c.surname().equals(ns) && c.pnr().equals(np))
                .findFirst()
                .map(c -> new DcsPassenger(c.flightNumber(), c.flightDate(), c.surname(), c.givenName(),
                        c.pnr(), c.seat(), true, c.provider()));
    }

    @Override
    public List<DcsPassenger> manifestForFlight(String flightNumber, LocalDate flightDate) {
        String nf = norm(flightNumber);
        return checkInsById.values().stream()
                .filter(c -> c.flightNumber().equals(nf) && c.flightDate().equals(flightDate))
                .sorted(Comparator.comparing(StoredCheckIn::seat))
                .map(c -> new DcsPassenger(c.flightNumber(), c.flightDate(), c.surname(), c.givenName(),
                        c.pnr(), c.seat(), true, c.provider()))
                .toList();
    }

    @Override
    public List<StoredCheckIn> latestCheckIns(int limit) {
        return checkInsById.values().stream()
                .sorted(Comparator.comparingLong(StoredCheckIn::id).reversed())
                .limit(limit)
                .toList();
    }

    @Override
    public IngestStats stats(long duplicatesRejected) {
        LocalDateTime last = checkInsById.values().stream()
                .map(StoredCheckIn::receivedAt)
                .max(Comparator.naturalOrder())
                .orElse(null);
        return new IngestStats("memory", passengersById.size(), flightsById.size(), checkInsById.size(),
                duplicatesRejected, last);
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
