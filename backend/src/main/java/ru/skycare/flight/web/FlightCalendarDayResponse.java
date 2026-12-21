package ru.skycare.flight.web;

import java.time.LocalDate;
import ru.skycare.flight.domain.FlightCalendarDay;

/** Строка календаря рейсов по дате (МСК): сериализуется как {date, total_flights, delayed_flights}. */
public record FlightCalendarDayResponse(LocalDate date, long totalFlights, long delayedFlights) {

    public static FlightCalendarDayResponse from(FlightCalendarDay day) {
        return new FlightCalendarDayResponse(day.date(), day.totalFlights(), day.delayedFlights());
    }
}
