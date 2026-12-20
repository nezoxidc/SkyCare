package ru.skycare.dcs.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Порт интеграции с внешними DCS-системами (Astra DCS, Leonardo, Сирена и др.).
 * В MVP реализован заглушкой в памяти; в продакшене заменяется HTTP/SITA-адаптером в слое infra.
 */
public interface DcsClient {

    Optional<DcsPassenger> findPassenger(String flightNumber, LocalDate flightDate, String surname, String pnr);

    default Optional<DcsPassenger> findByBooking(String normalizedPnr, String normalizedLastName) {
        return Optional.empty();
    }

    List<DcsPassenger> manifest(String flightNumber, LocalDate flightDate);

    void register(DcsPassenger passenger);
}
