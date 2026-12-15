package ru.skycare.caseflow.domain;

import java.util.List;
import java.util.Optional;

public interface CaseRepository {
    Optional<Case> findById(String id);

    Optional<Case> findByToken(String token);

    Optional<Case> findByKey(String naturalKey);

    List<Case> findByFlightId(String flightId);

    int countByFlightId(String flightId);

    int count();

    /**
     * Атомарно: сохраняет обращение, если с таким ключом ещё нет, и возвращает сохранённое
     * (то же, что INSERT ... ON CONFLICT DO NOTHING + SELECT). Защита от двух одновременных сканов.
     */
    Case insertIfAbsent(Case candidate);

    /** Сохраняет изменения существующего обращения (в т. ч. новый токен). */
    void save(Case c);
}
