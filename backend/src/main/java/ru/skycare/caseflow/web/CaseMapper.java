package ru.skycare.caseflow.web;

import org.springframework.stereotype.Component;
import ru.skycare.caseflow.application.CaseDetails;
import ru.skycare.caseflow.application.VerifyResult;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.flight.web.FlightMapper;

/** Преобразование результатов сервисов в JSON-ответы контракта. Единственное место, знающее форму ответа. */
@Component
public class CaseMapper {
    private final FlightMapper flights;

    public CaseMapper(FlightMapper flights) {
        this.flights = flights;
    }

    public CaseResponse toResponse(CaseDetails d) {
        Case c = d.caze();
        return new CaseResponse(c.id(), c.token(), c.status(), PassengerResponse.from(c),
                flights.toResponse(d.flight()), d.assessment().waitMinutes(), d.assessment().dayPart(),
                d.assessment().rulesVersion(),
                d.assessment().entitlements().stream().map(EntitlementResponse::from).toList(),
                d.services().stream().map(ServiceResponse::from).toList(), c.createdAt(), c.expiresAt());
    }

    public ServiceResponse toResponse(ServiceOrder order) {
        return ServiceResponse.from(order);
    }

    public VerifyResponse toResponse(VerifyResult r) {
        return new VerifyResponse(r.decision(), r.reason(), r.message(),
                r.service() == null ? null : ServiceResponse.from(r.service()),
                r.caze() == null ? null : PassengerResponse.from(r.caze()),
                r.flight() == null ? null : flights.toResponse(r.flight()));
    }
}
