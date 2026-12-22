package ru.skycare.dcs.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Репозиторий для сохранения и чтения посадочных талонов из DCS (таблица data.passes в PostgreSQL / in-memory в тестах). */
public interface IngestRepository {

    Optional<Long> findFlightId(String flightNumber, LocalDate flightDate);

    /**
     * Вставляет посадочный талон в data.passes (scanned_at остаётся NULL до сканирования пассажиром).
     * Возвращает empty при дубле (по event_id, (flight_id, pnr, full_name) или (flight_id, barcode)).
     */
    Optional<StoredCheckIn> insertCheckInIfAbsent(long flightId, IngestCheckIn checkIn);

    Optional<DcsPassenger> findCheckedInPassenger(String flightNumber, LocalDate flightDate, String surname, String pnr);

    default Optional<DcsPassenger> findCheckedInPassengerByBooking(String normalizedPnr, String normalizedLastName) {
        return Optional.empty();
    }

    List<DcsPassenger> manifestForFlight(String flightNumber, LocalDate flightDate);

    default List<StoredCheckIn> checkInsForFlight(String flightNumber, LocalDate flightDate) {
        return List.of();
    }

    List<StoredCheckIn> latestCheckIns(int limit);

    /**
     * Поиск и постраничная выдача по всем посадочным талонам без ограничения по размеру выборки.
     */
    default StoredCheckInPage searchCheckIns(String query, int offset, int limit) {
        List<StoredCheckIn> items = latestCheckIns(limit);
        return new StoredCheckInPage(items, items.size(), false);
    }

    IngestStats stats(long duplicatesRejected);
}
