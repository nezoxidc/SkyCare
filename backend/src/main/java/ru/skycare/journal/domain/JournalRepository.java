package ru.skycare.journal.domain;

import java.util.List;
import ru.skycare.entitlement.domain.ServiceType;

public interface JournalRepository {
    void add(JournalEntry entry);

    /** Новые записи первыми; flightId и serviceType — необязательные фильтры. */
    List<JournalEntry> find(String flightId, ServiceType serviceType, int limit);
}
