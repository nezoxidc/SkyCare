package ru.skycare.journal.domain;

import java.time.LocalDateTime;
import ru.skycare.entitlement.domain.ServiceType;

/** Запись журнала: кто, когда и что сделал. Только добавляется, не изменяется. */
public record JournalEntry(String id, LocalDateTime timestamp, JournalEvent event, String caseId, String serviceId,
                           ServiceType serviceType, String flightId, String flightNumber, String actor,
                           String details) {}
