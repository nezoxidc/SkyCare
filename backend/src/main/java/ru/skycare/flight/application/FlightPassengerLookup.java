package ru.skycare.flight.application;

import java.util.List;
import ru.skycare.flight.domain.Flight;

/** Порт получения списка зарегистрированных пассажиров рейса (реализуется в caseflow, чтобы не создавать цикл). */
public interface FlightPassengerLookup {
    List<FlightPassenger> findForFlight(Flight flight);
}
