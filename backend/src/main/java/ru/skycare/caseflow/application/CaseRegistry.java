package ru.skycare.caseflow.application;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.skycare.boardingpass.domain.BoardingPass;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.CaseEvents;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.common.event.DomainEventPublisher;
import ru.skycare.common.id.Sequences;
import ru.skycare.flight.domain.Flight;

/** Открывает обращение по талону либо возвращает уже существующее (идемпотентность скана) с новым токеном. */
@Service
public class CaseRegistry {
    private final CaseRepository cases;
    private final CaseSettings settings;
    private final Sequences ids;
    private final Clock clock;
    private final DomainEventPublisher events;

    public CaseRegistry(CaseRepository cases, CaseSettings settings, Sequences ids, Clock clock,
                        DomainEventPublisher events) {
        this.cases = cases;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
        this.events = events;
    }

    public Case openOrRenew(Flight flight, BoardingPass pass) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        Case existing = cases.findByKey(Case.naturalKey(flight.id(), pass)).orElse(null);
        if (existing == null) {
            Case fresh = Case.open(String.format("CASE-%04d", ids.next("CASE")), newToken(), flight.id(), pass, now,
                    settings.tokenTtl());
            Case stored = cases.insertIfAbsent(fresh);
            if (stored == fresh) {
                events.publish(new CaseEvents.CaseCreated(stored.id(), flight.id(), flight.flightNumber(),
                        stored.surname(), stored.pnr()));
                return stored;
            }
            existing = stored;   // параллельный скан успел раньше
        }
        existing.renewToken(newToken(), now.plus(settings.tokenTtl()));
        cases.save(existing);
        return existing;
    }

    /**
     * Вход по PNR и фамилии: если у обращения уже есть действующий (не истёкший) case_token,
     * переиспользуем его, чтобы веб-кабинет и Telegram-бот не аннулировали токены друг друга.
     * Новый токен выпускается только при первом открытии либо после истечения срока прежнего.
     */
    public Case openOrReuseActive(Flight flight, BoardingPass pass) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        Case existing = cases.findByKey(Case.naturalKey(flight.id(), pass)).orElse(null);
        if (existing == null) {
            Case fresh = Case.open(String.format("CASE-%04d", ids.next("CASE")), newToken(), flight.id(), pass, now,
                    settings.tokenTtl());
            Case stored = cases.insertIfAbsent(fresh);
            if (stored == fresh) {
                events.publish(new CaseEvents.CaseCreated(stored.id(), flight.id(), flight.flightNumber(),
                        stored.surname(), stored.pnr()));
                return stored;
            }
            existing = stored;
        }
        if (existing.isExpiredAt(now)) {
            existing.renewToken(newToken(), now.plus(settings.tokenTtl()));
            cases.save(existing);
        }
        return existing;
    }

    private static String newToken() {
        return "case.tok-" + UUID.randomUUID();
    }
}
