package ru.skycare.flight.domain;

public final class FlightEvents {
    private FlightEvents() {}

    /** Фактический вылет изменён: права пассажиров нужно пересчитать. */
    public record FlightDelayUpdated(String flightId, String flightNumber, int delayMinutes, DelaySource source,
                                     String comment, String actor) {}
}
