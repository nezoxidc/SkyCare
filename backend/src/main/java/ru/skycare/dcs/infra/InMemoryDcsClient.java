package ru.skycare.dcs.infra;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import ru.skycare.dcs.domain.DcsClient;
import ru.skycare.dcs.domain.DcsPassenger;

/**
 * Заглушка DCS для MVP (имитация реестра зарегистрированных пассажиров Astra DCS / Leonardo в памяти).
 * Наполняется тестовыми пассажирами в DemoDataLoader (профиль demo).
 */
@Component
public class InMemoryDcsClient implements DcsClient {
    private final Map<String, DcsPassenger> passengers = new ConcurrentHashMap<>();

    @Override
    public Optional<DcsPassenger> findPassenger(String flightNumber, LocalDate flightDate, String surname, String pnr) {
        return Optional.ofNullable(passengers.get(key(flightNumber, flightDate, surname, pnr)));
    }

    @Override
    public List<DcsPassenger> manifest(String flightNumber, LocalDate flightDate) {
        String normFlight = norm(flightNumber);
        return passengers.values().stream()
                .filter(p -> norm(p.flightNumber()).equals(normFlight) && p.flightDate().equals(flightDate))
                .sorted(Comparator.comparing(DcsPassenger::seat))
                .toList();
    }

    @Override
    public void register(DcsPassenger passenger) {
        passengers.put(key(passenger.flightNumber(), passenger.flightDate(), passenger.surname(), passenger.pnr()),
                passenger);
    }

    private static String key(String flightNumber, LocalDate date, String surname, String pnr) {
        return norm(flightNumber) + "|" + date + "|" + norm(surname) + "|" + norm(pnr);
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
