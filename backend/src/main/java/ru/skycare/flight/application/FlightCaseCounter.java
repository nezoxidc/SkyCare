package ru.skycare.flight.application;

/** Порт: сколько обращений открыто по рейсу. Реализует модуль обращений — так рейсы не зависят от него. */
public interface FlightCaseCounter {
    int countFor(String flightId);
}
