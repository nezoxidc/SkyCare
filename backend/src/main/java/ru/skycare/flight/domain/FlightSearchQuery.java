package ru.skycare.flight.domain;

import java.time.LocalDate;

/** Параметры расширенного поиска и пагинации предстоящих рейсов без ограничения 48-часовым окном. */
public record FlightSearchQuery(
        LocalDate date,
        LocalDate fromDate,
        LocalDate toDate,
        FlightStatus status,
        String airport,
        String q,
        int page,
        int size
) {
    public static final int DEFAULT_SIZE = 500;
    public static final int MAX_SIZE = 500;

    public FlightSearchQuery {
        page = Math.max(0, page);
        size = Math.max(1, Math.min(size, MAX_SIZE));
        airport = (airport == null || airport.isBlank()) ? null : airport.trim();
        q = (q == null || q.isBlank()) ? null : q.trim();
    }

    public long offset() {
        return (long) page * size;
    }
}
