package ru.skycare.flight.domain;

import java.time.LocalDate;

/** Агрегация предстоящих рейсов за одну календарную дату по московскому времени (Europe/Moscow). */
public record FlightCalendarDay(LocalDate date, long totalFlights, long delayedFlights) {}
