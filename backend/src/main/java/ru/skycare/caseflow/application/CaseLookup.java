package ru.skycare.caseflow.application;

import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderEvents.Ctx;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

/** Загрузка обращения и рейса с единообразными ошибками 404 + сборка контекста для событий. */
@Service
public class CaseLookup {
    private final CaseRepository cases;
    private final FlightRepository flights;

    public CaseLookup(CaseRepository cases, FlightRepository flights) {
        this.cases = cases;
        this.flights = flights;
    }

    public Case requireCase(String caseId) {
        return cases.findById(caseId)
                .orElseThrow(() -> new AppException(ErrorCode.CASE_NOT_FOUND, "Обращение не найдено"));
    }

    public Flight requireFlight(String flightId) {
        return flights.findById(flightId)
                .orElseThrow(() -> new AppException(ErrorCode.FLIGHT_NOT_FOUND, "Рейс не найден"));
    }

    public Flight flightOf(Case c) {
        return requireFlight(c.flightId());
    }

    public Ctx contextOf(ServiceOrder order) {
        Case c = requireCase(order.caseId());
        return new Ctx(c.id(), order.id(), order.serviceType(), c.flightId(), flightOf(c).flightNumber());
    }
}
