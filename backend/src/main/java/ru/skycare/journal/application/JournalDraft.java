package ru.skycare.journal.application;

import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.journal.domain.JournalEvent;

/** Что нужно записать; id и время проставляет JournalService. */
public record JournalDraft(JournalEvent event, String caseId, String serviceId, ServiceType serviceType,
                           String flightId, String flightNumber, String actor, String details) {}
