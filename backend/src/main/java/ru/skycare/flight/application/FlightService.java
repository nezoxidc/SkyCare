package ru.skycare.flight.application;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Service;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.common.event.DomainEventPublisher;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightEvents;
import ru.skycare.flight.domain.FlightFilter;
import ru.skycare.flight.domain.FlightRepository;

@Service
public class FlightService {
    private final FlightRepository flights;
    private final DomainEventPublisher events;

    public FlightService(FlightRepository flights, DomainEventPublisher events) {
        this.flights = flights;
        this.events = events;
    }

    public List<Flight> list(FlightFilter filter) {
        return flights.findAll().stream().filter(filter::matches).toList();
    }

    public Flight get(String flightId) {
        return flights.findById(flightId)
                .orElseThrow(() -> new AppException(ErrorCode.FLIGHT_NOT_FOUND, "Рейс не найден"));
    }

    /** Ручной ввод фактического вылета. Пересчёт прав — дело подписчиков события. */
    public Flight updateDelay(String flightId, LocalDateTime actualDeparture, DelaySource source, String comment,
                              String actor) {
        if (actualDeparture == null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Нужно поле actual_departure");
        }
        Flight flight = get(flightId);
        flight.applyDelay(actualDeparture, source);
        flights.save(flight);
        events.publish(new FlightEvents.FlightDelayUpdated(flight.id(), flight.flightNumber(),
                flight.delayMinutes(), flight.delaySource(), comment, actor));
        return flight;
    }
}
