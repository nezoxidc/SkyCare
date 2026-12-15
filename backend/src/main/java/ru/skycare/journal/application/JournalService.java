package ru.skycare.journal.application;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import ru.skycare.common.id.Sequences;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.journal.domain.JournalEntry;
import ru.skycare.journal.domain.JournalRepository;

@Service
public class JournalService {
    private static final int DEFAULT_LIMIT = 100;

    private final JournalRepository journal;
    private final Sequences ids;
    private final Clock clock;

    public JournalService(JournalRepository journal, Sequences ids, Clock clock) {
        this.journal = journal;
        this.ids = ids;
        this.clock = clock;
    }

    public void record(JournalDraft d) {
        journal.add(new JournalEntry(String.format("LOG-%04d", ids.next("LOG")),
                LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS), d.event(), d.caseId(), d.serviceId(),
                d.serviceType(), d.flightId(), d.flightNumber(), d.actor(), d.details()));
    }

    public List<JournalEntry> query(String flightId, ServiceType serviceType, Integer limit) {
        return journal.find(flightId, serviceType, limit == null || limit < 1 ? DEFAULT_LIMIT : limit);
    }
}
