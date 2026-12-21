package ru.skycare.caseflow.infra;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Repository;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.CaseRepository;

/** Хранилище в памяти. Методы synchronized — это замена атомарности SQL-операций, а не бизнес-замок. */
@Repository
public class InMemoryCaseRepository implements CaseRepository {
    private final Map<String, Case> byId = new LinkedHashMap<>();
    private final Map<String, Case> byKey = new HashMap<>();
    private final Map<String, Case> byToken = new HashMap<>();
    private final Map<String, String> tokenByCaseId = new HashMap<>();

    @Override
    public synchronized Optional<Case> findById(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    @Override
    public synchronized Optional<Case> findByToken(String token) {
        return Optional.ofNullable(byToken.get(token));
    }

    @Override
    public synchronized Optional<Case> findByKey(String naturalKey) {
        return Optional.ofNullable(byKey.get(naturalKey));
    }

    @Override
    public synchronized List<Case> findByFlightId(String flightId) {
        return byId.values().stream().filter(c -> c.flightId().equals(flightId)).toList();
    }

    @Override
    public synchronized int countByFlightId(String flightId) {
        return (int) byId.values().stream().filter(c -> c.flightId().equals(flightId)).count();
    }

    @Override
    public synchronized int count() {
        return byId.size();
    }

    @Override
    public synchronized Case insertIfAbsent(Case candidate) {
        Case existing = byKey.get(candidate.key());
        if (existing != null) return existing;
        byId.put(candidate.id(), candidate);
        byKey.put(candidate.key(), candidate);
        index(candidate);
        return candidate;
    }

    @Override
    public synchronized void save(Case c) {
        byId.put(c.id(), c);
        index(c);
    }

    @Override
    public synchronized int deleteByFlightIds(Collection<String> flightIds) {
        if (flightIds == null || flightIds.isEmpty()) {
            return 0;
        }
        Set<String> targets = Set.copyOf(flightIds);
        List<Case> toRemove = byId.values().stream()
                .filter(c -> targets.contains(c.flightId()))
                .toList();
        for (Case c : toRemove) {
            byId.remove(c.id());
            byKey.remove(c.key());
            String tok = tokenByCaseId.remove(c.id());
            if (tok != null) {
                byToken.remove(tok);
            }
            byToken.remove(c.token());
        }
        return toRemove.size();
    }

    private void index(Case c) {
        String old = tokenByCaseId.put(c.id(), c.token());
        if (old != null) byToken.remove(old);
        byToken.put(c.token(), c);
    }
}
