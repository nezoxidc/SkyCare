package ru.skycare.dcs.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Репозиторий для сохранения и чтения данных, поступающих из DCS (PostgreSQL в рантайме, in-memory в юнит-тестах). */
public interface IngestRepository {

    long upsertFlight(IngestFlight flight);

    int upsertFlightsBatch(List<IngestFlight> flights);

    long upsertPassenger(IngestPassenger passenger);

    Optional<Long> findFlightId(String flightNumber, LocalDate flightDate);

    /**
     * Вставляет регистрацию. Возвращает empty, если это дубль (по event_id или паре flight_id + passenger_id).
     */
    Optional<StoredCheckIn> insertCheckInIfAbsent(long flightId, long passengerId, IngestCheckIn checkIn);

    Optional<DcsPassenger> findCheckedInPassenger(String flightNumber, LocalDate flightDate, String surname, String pnr);

    List<DcsPassenger> manifestForFlight(String flightNumber, LocalDate flightDate);

    List<StoredCheckIn> latestCheckIns(int limit);

    IngestStats stats(long duplicatesRejected);
}
