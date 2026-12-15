package ru.skycare.journal.web;

import java.time.LocalDateTime;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.journal.domain.JournalEntry;
import ru.skycare.journal.domain.JournalEvent;

public record JournalEntryResponse(String id, LocalDateTime timestamp, JournalEvent event, String caseId,
                                   String serviceId, ServiceType serviceType, String flightNumber, String actor,
                                   String details) {

    static JournalEntryResponse from(JournalEntry e) {
        return new JournalEntryResponse(e.id(), e.timestamp(), e.event(), e.caseId(), e.serviceId(),
                e.serviceType(), e.flightNumber(), e.actor(), e.details());
    }
}
