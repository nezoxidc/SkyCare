package ru.skycare.dcs.infra;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import ru.skycare.common.time.MoscowTime;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.domain.IngestStats;
import ru.skycare.dcs.domain.StoredCheckIn;
import ru.skycare.dcs.domain.StoredCheckInPage;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;
import ru.skycare.flight.domain.FlightStatus;

/** In-memory реализация IngestRepository для изолированных юнит- и мок-тестов без PostgreSQL. */
public class InMemoryIngestRepository implements IngestRepository {
    private final FlightRepository flights;
    private final AtomicLong flightSeq = new AtomicLong(1);
    private final AtomicLong passSeq = new AtomicLong(1);

    private final Map<String, Long> flightKeyToId = new ConcurrentHashMap<>();
    private final Map<Long, Flight> flightsById = new ConcurrentHashMap<>();
    private final Set<String> uniquePassengers = ConcurrentHashMap.newKeySet();

    private final Map<String, Long> eventIdIndex = new ConcurrentHashMap<>();
    private final Map<String, Long> flightPaxIndex = new ConcurrentHashMap<>();
    private final Map<Long, StoredCheckIn> checkInsById = new ConcurrentHashMap<>();

    public InMemoryIngestRepository(FlightRepository flights) {
        this.flights = flights;
    }

    @Override
    public synchronized Optional<Long> findFlightId(String flightNumber, LocalDate flightDate) {
        return flights.findByNumberAndDate(null, flightNumber, flightDate).map(f -> {
            String key = norm(f.flightNumber()) + "|" + f.flightDate();
            long id = flightKeyToId.computeIfAbsent(key, k -> flightSeq.getAndIncrement());
            flightsById.put(id, f);
            return id;
        });
    }

    @Override
    public synchronized Optional<StoredCheckIn> insertCheckInIfAbsent(long flightId, IngestCheckIn c) {
        IngestPassenger p = c.passenger();
        String fullName = buildFullName(p);
        String paxIdentity = (p.documentType() != null && !p.documentType().isBlank()
                && p.documentNumber() != null && !p.documentNumber().isBlank())
                ? norm(p.documentType()) + "|" + norm(p.documentNumber())
                : fullName;
        String fpKey = flightId + "|" + paxIdentity;
        if (eventIdIndex.containsKey(c.eventId()) || flightPaxIndex.containsKey(fpKey)) {
            return Optional.empty();
        }
        Flight f = flightsById.get(flightId);
        long id = passSeq.getAndIncrement();
        LocalDateTime now = MoscowTime.now();
        StoredCheckIn stored = new StoredCheckIn(
                id, c.eventId(), flightId, id,
                norm(f.flightNumber()), f.flightDate(), norm(f.origin()), norm(f.destination()),
                norm(p.surname()), norm(p.givenName()), norm(p.citizenship()),
                norm(p.documentType()), norm(p.documentNumber()), p.phone(),
                norm(c.pnr()), norm(c.seat()),
                c.compartment() == null ? "Y" : norm(c.compartment()),
                c.barcode(),
                c.provider() == null ? DcsProvider.S7_DCS : c.provider(),
                c.checkedInAt() == null ? now : c.checkedInAt(),
                now);
        eventIdIndex.put(c.eventId(), id);
        flightPaxIndex.put(fpKey, id);
        uniquePassengers.add(paxIdentity);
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
                        c.pnr(), c.seat(), true, c.provider(), c.phone()));
    }

    @Override
    public Optional<DcsPassenger> findCheckedInPassengerByBooking(String normalizedPnr, String normalizedLastName) {
        if (normalizedPnr == null || normalizedPnr.isBlank()
                || normalizedLastName == null || normalizedLastName.isBlank()) {
            return Optional.empty();
        }
        String np = norm(normalizedPnr);
        String nl = norm(normalizedLastName);
        return checkInsById.values().stream()
                .filter(c -> norm(c.pnr()).equals(np) && matchesSurname(c, nl))
                .max(Comparator
                        .comparing((StoredCheckIn c) -> {
                            Flight f = flightsById.get(c.flightId());
                            return f != null && f.status() == FlightStatus.DELAYED;
                        })
                        .thenComparing(StoredCheckIn::flightDate)
                        .thenComparingLong(StoredCheckIn::id))
                .map(c -> new DcsPassenger(c.flightNumber(), c.flightDate(), c.surname(), c.givenName(),
                        c.pnr(), c.seat(), true, c.provider(), c.phone()));
    }

    @Override
    public List<DcsPassenger> manifestForFlight(String flightNumber, LocalDate flightDate) {
        String nf = norm(flightNumber);
        return checkInsById.values().stream()
                .filter(c -> c.flightNumber().equals(nf) && c.flightDate().equals(flightDate))
                .sorted(Comparator.comparing(StoredCheckIn::seat))
                .map(c -> new DcsPassenger(c.flightNumber(), c.flightDate(), c.surname(), c.givenName(),
                        c.pnr(), c.seat(), true, c.provider(), c.phone()))
                .toList();
    }

    @Override
    public List<StoredCheckIn> checkInsForFlight(String flightNumber, LocalDate flightDate) {
        String nf = norm(flightNumber);
        return checkInsById.values().stream()
                .filter(c -> c.flightNumber().equals(nf) && c.flightDate().equals(flightDate))
                .sorted(Comparator.comparing(StoredCheckIn::seat).thenComparingLong(StoredCheckIn::id))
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
    public StoredCheckInPage searchCheckIns(String query, int offset, int limit) {
        int safeOffset = Math.max(0, offset);
        int safeLimit = Math.max(1, Math.min(limit, 500));
        String needle = (query == null || query.isBlank()) ? null : query.trim().toUpperCase(Locale.ROOT);
        List<StoredCheckIn> matching = checkInsById.values().stream()
                .filter(c -> needle == null || matchesSearchQuery(c, needle))
                .sorted(Comparator.comparingLong(StoredCheckIn::id).reversed())
                .toList();
        long total = matching.size();
        if (safeOffset >= matching.size()) {
            return new StoredCheckInPage(List.of(), total, false);
        }
        int end = Math.min(matching.size(), safeOffset + safeLimit);
        List<StoredCheckIn> items = List.copyOf(matching.subList(safeOffset, end));
        return new StoredCheckInPage(items, total, end < total);
    }

    @Override
    public IngestStats stats(long duplicatesRejected) {
        LocalDateTime last = checkInsById.values().stream()
                .map(StoredCheckIn::receivedAt)
                .max(Comparator.naturalOrder())
                .orElse(null);
        return new IngestStats("memory", uniquePassengers.size(), flights.findAll().size(), checkInsById.size(),
                duplicatesRejected, last);
    }

    private static String buildFullName(IngestPassenger p) {
        String sur = norm(p.surname());
        String giv = norm(p.givenName());
        String pat = p.patronymic() == null || p.patronymic().isBlank() ? null : norm(p.patronymic());
        return pat == null ? (sur + " " + giv).trim() : (sur + " " + giv + " " + pat).trim();
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean matchesSearchQuery(StoredCheckIn c, String needle) {
        String fullName = (c.givenName() == null || c.givenName().isBlank())
                ? norm(c.surname())
                : (norm(c.surname()) + " " + norm(c.givenName())).trim();
        return containsUpper(c.pnr(), needle)
                || fullName.contains(needle)
                || containsUpper(c.phone(), needle)
                || containsUpper(c.flightNumber(), needle)
                || containsUpper(c.seat(), needle)
                || (c.flightDate() != null && c.flightDate().toString().contains(needle));
    }

    private static boolean containsUpper(String value, String needle) {
        return value != null && value.toUpperCase(Locale.ROOT).contains(needle);
    }

    private static boolean matchesSurname(StoredCheckIn c, String normalizedLastName) {
        String sur = norm(c.surname());
        if (sur.equals(normalizedLastName)) return true;
        if (sur.split("\\s+")[0].equals(normalizedLastName)) return true;
        if (sur.split("/")[0].equals(normalizedLastName)) return true;
        String full = (sur + " " + norm(c.givenName())).trim();
        return full.equals(normalizedLastName)
                || full.split("\\s+")[0].equals(normalizedLastName)
                || full.split("/")[0].equals(normalizedLastName);
    }
}
