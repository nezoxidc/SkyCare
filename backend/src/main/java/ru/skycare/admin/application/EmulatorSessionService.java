package ru.skycare.admin.application;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;

/**
 * In-memory хранилище непрозрачных cookie-сессий администратора для доступа к /emulators-gate/.
 * TTL = 4 часа (14400 секунд).
 */
@Service
public class EmulatorSessionService {
    public static final String COOKIE_NAME = "skycare_emu_session";
    public static final String GATE_URL = "/emulators-gate/";
    public static final String COOKIE_PATH = "/";
    public static final Duration SESSION_TTL = Duration.ofHours(4);

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Instant> sessions = new ConcurrentHashMap<>();
    private final Clock clock;
    private final AccessControl access;

    public EmulatorSessionService(Clock clock, AccessControl access) {
        this.clock = clock;
        this.access = access;
    }

    public String createSession() {
        pruneExpired();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.put(id, clock.instant().plus(SESSION_TTL));
        return id;
    }

    public boolean isValidSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        String trimmed = sessionId.trim();
        Instant expiresAt = sessions.get(trimmed);
        if (expiresAt == null) {
            return false;
        }
        if (!expiresAt.isAfter(clock.instant())) {
            sessions.remove(trimmed);
            return false;
        }
        return true;
    }

    public void invalidate(String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) {
            sessions.remove(sessionId.trim());
        }
    }

    public boolean isAdminBearer(String authHeader) {
        Optional<User> user = findBearerUser(authHeader);
        return user.isPresent() && user.get().role() == Role.ADMIN;
    }

    public Optional<User> findBearerUser(String authHeader) {
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7) || authHeader.length() <= 7) {
            return Optional.empty();
        }
        String token = authHeader.substring(7).trim();
        if (token.isEmpty()) {
            return Optional.empty();
        }
        return access.findUser(token);
    }

    public long ttlSeconds() {
        return SESSION_TTL.toSeconds();
    }

    private void pruneExpired() {
        Instant now = clock.instant();
        sessions.entrySet().removeIf(e -> !e.getValue().isAfter(now));
    }
}
