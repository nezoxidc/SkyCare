package ru.skycare.flight.domain;

public final class FlightEvents {
    private FlightEvents() {}

    /** Фактический вылет изменён: права пассажиров нужно пересчитать. */
    public record FlightDelayUpdated(String flightId, String flightNumber, int delayMinutes, DelaySource source,
                                     String comment, String actor) {}

    /** Сотрудник авиакомпании загрузил новый или обновлённый рейс. */
    public record FlightUploaded(String flightId, String flightNumber, String route, String actor) {}

    /** Сотрудник авиакомпании массово импортировал расписание рейсов. */
    public record FlightsImported(int count, String actor) {}
}
