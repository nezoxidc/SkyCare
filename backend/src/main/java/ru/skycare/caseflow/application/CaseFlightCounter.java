package ru.skycare.caseflow.application;

import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.flight.application.FlightCaseCounter;

/** Реализация порта модуля рейсов: сколько обращений открыто по рейсу. */
@Service
public class CaseFlightCounter implements FlightCaseCounter {
    private final CaseRepository cases;

    public CaseFlightCounter(CaseRepository cases) {
        this.cases = cases;
    }

    @Override
    public int countFor(String flightId) {
        return cases.countByFlightId(flightId);
    }
}
