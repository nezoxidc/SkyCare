package ru.skycare.partner.hotel.application;

import java.time.LocalDateTime;
import ru.skycare.caseflow.domain.ServiceStatus;

public record Booking(String serviceId, String reference, ServiceStatus status, String surname, String flightNumber,
                      LocalDateTime issuedAt) {}
