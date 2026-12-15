package ru.skycare.caseflow.domain;

import java.time.Duration;
import java.time.LocalDateTime;
import ru.skycare.boardingpass.domain.BoardingPass;

/** Обращение пассажира: создаётся первым сканом талона, живёт по токену с ограниченным сроком. */
public final class Case {
    private final String id;
    private final String flightId;
    private final String surname;
    private final String givenName;
    private final String pnr;
    private final String seat;
    private final String phone;
    private final LocalDateTime createdAt;
    private String token;
    private LocalDateTime expiresAt;
    private final CaseStatus status = CaseStatus.ACTIVE;

    private Case(String id, String token, String flightId, BoardingPass pass, LocalDateTime now, Duration ttl) {
        this.id = id;
        this.token = token;
        this.flightId = flightId;
        this.surname = pass.surname();
        this.givenName = pass.givenName();
        this.pnr = pass.pnr();
        this.seat = pass.seat();
        this.phone = pass.phone();
        this.createdAt = now;
        this.expiresAt = now.plus(ttl);
    }

    public static Case open(String id, String token, String flightId, BoardingPass pass, LocalDateTime now,
                            Duration ttl) {
        return new Case(id, token, flightId, pass, now, ttl);
    }

    /** Один и тот же талон на один и тот же рейс всегда даёт один и тот же ключ — на нём держится идемпотентность скана. */
    public static String naturalKey(String flightId, BoardingPass pass) {
        return flightId + "|" + pass.surname() + "|" + pass.pnr() + "|" + pass.seat();
    }

    public String key() { return flightId + "|" + surname + "|" + pnr + "|" + seat; }

    public void renewToken(String newToken, LocalDateTime newExpiry) {
        this.token = newToken;
        this.expiresAt = newExpiry;
    }

    public boolean isExpiredAt(LocalDateTime now) { return now.isAfter(expiresAt); }

    public String id() { return id; }
    public String flightId() { return flightId; }
    public String surname() { return surname; }
    public String givenName() { return givenName; }
    public String pnr() { return pnr; }
    public String seat() { return seat; }
    public String phone() { return phone; }
    public String token() { return token; }
    public LocalDateTime createdAt() { return createdAt; }
    public LocalDateTime expiresAt() { return expiresAt; }
    public CaseStatus status() { return status; }
}
