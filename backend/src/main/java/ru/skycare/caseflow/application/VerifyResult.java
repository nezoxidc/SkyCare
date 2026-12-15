package ru.skycare.caseflow.application;

import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.common.ReasonCode;
import ru.skycare.flight.domain.Flight;

/** Итог проверки партнёром. service / caze / flight могут быть null, если талон неизвестен. */
public record VerifyResult(Decision decision, ReasonCode reason, String message, ServiceOrder service, Case caze,
                           Flight flight) {}
