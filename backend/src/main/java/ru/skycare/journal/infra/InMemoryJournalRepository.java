package ru.skycare.journal.infra;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.journal.domain.JournalEntry;
import ru.skycare.journal.domain.JournalRepository;

public class InMemoryJournalRepository implements JournalRepository {
    private final List<JournalEntry> entries = new ArrayList<>();

    @Override
    public synchronized void add(JournalEntry entry) {
        entries.add(entry);
    }

    @Override
    public synchronized List<JournalEntry> find(String flightId, ServiceType serviceType, int limit) {
        List<JournalEntry> out = new ArrayList<>();
        for (JournalEntry e : entries) {
            if (flightId != null && !flightId.equals(e.flightId())) continue;
            if (serviceType != null && serviceType != e.serviceType()) continue;
            out.add(e);
        }
        Collections.reverse(out);
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }
}
