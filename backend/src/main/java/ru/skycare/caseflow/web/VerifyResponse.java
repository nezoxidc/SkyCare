package ru.skycare.caseflow.web;

import ru.skycare.caseflow.application.Decision;
import ru.skycare.common.ReasonCode;
import ru.skycare.flight.web.FlightResponse;

public record VerifyResponse(Decision decision, ReasonCode reasonCode, String message, ServiceResponse service,
                             PassengerResponse passenger, FlightResponse flight) {}
