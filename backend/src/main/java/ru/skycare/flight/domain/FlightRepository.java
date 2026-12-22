package ru.skycare.flight.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface FlightRepository {
    Optional<Flight> findById(String id);

    Optional<Flight> findByNumberAndDate(String carrier, String flightNumber, LocalDate date);

    List<Flight> findAll();

    /**
     * Календарь предстоящих рейсов по датам МСК в окне (nowMsk, nowMsk + days], отсортированный по date ASC.
     */
    default List<FlightCalendarDay> calendar(int days) {
        return List.of();
    }

    /**
     * Поиск и пагинация по всем предстоящим рейсам (без 48-часового ограничения), сначала задержанные,
     * затем по возрастанию эффективного времени вылета.
     */
    default FlightPage search(FlightSearchQuery query) {
        List<Flight> all = findAll();
        return new FlightPage(all, all.size(), false);
    }

    void save(Flight flight);

    /** Создать или обновить рейс по (flightNumber, scheduledDeparture), вернуть сохранённый экземпляр с присвоенным id. */
    Flight upsert(Flight flight);

    /** Пакетная загрузка рейсов сотрудником авиакомпании. */
    int upsertBatch(List<Flight> flights);

    /**
     * Удаляет рейсы, чьё эффективное время вылета COALESCE(actual_departure, scheduled_departure) <= cutoff (МСК),
     * и возвращает доменные идентификаторы удалённых рейсов (например, FL-42).
     */
    List<String> deleteDepartedBefore(LocalDateTime cutoff);
}
