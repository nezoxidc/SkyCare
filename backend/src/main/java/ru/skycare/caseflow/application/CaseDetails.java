package ru.skycare.caseflow.application;

import java.util.List;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.entitlement.domain.EntitlementAssessment;
import ru.skycare.flight.domain.Flight;

/** Всё, что нужно показать по обращению: пассажир, рейс, права и выданные услуги. */
public record CaseDetails(Case caze, Flight flight, EntitlementAssessment assessment, List<ServiceOrder> services) {}
