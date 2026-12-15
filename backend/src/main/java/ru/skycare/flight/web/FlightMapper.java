package ru.skycare.flight.web;

import org.springframework.stereotype.Component;
import ru.skycare.flight.application.FlightCaseCounter;
import ru.skycare.flight.domain.Flight;

/** Публичный: нужен и другим модулям (обращение содержит краткие данные рейса). */
@Component
public class FlightMapper {
    private final FlightCaseCounter counter;

    public FlightMapper(FlightCaseCounter counter) {
        this.counter = counter;
    }

    public FlightResponse toResponse(Flight flight) {
        return FlightResponse.from(flight, counter.countFor(flight.id()));
    }
}
