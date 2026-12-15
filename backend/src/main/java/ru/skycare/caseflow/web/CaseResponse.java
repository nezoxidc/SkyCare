package ru.skycare.caseflow.web;

import java.time.LocalDateTime;
import java.util.List;
import ru.skycare.caseflow.domain.CaseStatus;
import ru.skycare.entitlement.domain.DayPart;
import ru.skycare.flight.web.FlightResponse;

public record CaseResponse(String id, String caseToken, CaseStatus status, PassengerResponse passenger,
                           FlightResponse flight, int waitMinutes, DayPart dayPart, String rulesVersion,
                           List<EntitlementResponse> entitlements, List<ServiceResponse> services,
                           LocalDateTime createdAt, LocalDateTime expiresAt) {}
