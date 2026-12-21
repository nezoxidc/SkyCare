package ru.skycare.admin.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.admin.application.EmulatorSessionService;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

/** Админ-шлюз доступа к веб-интерфейсу эмуляторов (/emulators-gate/) через HttpOnly cookie или Bearer admin. */
@RestController
@Tag(name = "Администрирование", description = "Доступ к эмуляторам, статус каналов уведомлений и генерация штрихкодов (строго admin)")
public class EmulatorGateController {
    private static final String AUTH = "Authorization";

    private final AccessControl access;
    private final EmulatorSessionService sessions;

    public EmulatorGateController(AccessControl access, EmulatorSessionService sessions) {
        this.access = access;
        this.sessions = sessions;
    }

    @PostMapping("/api/v1/admin/emulators/session")
    @Operation(
            summary = "Создать cookie-сессию для доступа к эмуляторам",
            description = "СТРОГО роль admin (Bearer). Выдаёт HttpOnly cookie skycare_emu_session (Path=/) на 4 часа для доступа к /emulators-gate/, logout и /api/v1/admin/barcodes/render.")
    public Map<String, Object> createSession(
            @RequestHeader(value = AUTH, required = false) String authHeader,
            HttpServletResponse response) {
        access.requireStrict(authHeader, Role.ADMIN);
        String sessionId = sessions.createSession();
        long maxAge = sessions.ttlSeconds();
        ResponseCookie cookie = ResponseCookie.from(EmulatorSessionService.COOKIE_NAME, sessionId)
                .path(EmulatorSessionService.COOKIE_PATH)
                .httpOnly(true)
                .sameSite("Lax")
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("url", EmulatorSessionService.GATE_URL);
        body.put("expires_in_seconds", maxAge);
        return body;
    }

    @GetMapping("/api/v1/admin/emulators/verify")
    @Operation(
            summary = "Проверить доступ администратора к эмуляторам (для Nginx auth_request)",
            description = "Проверяет валидную cookie skycare_emu_session или Bearer-токен роли admin. Возвращает 200 OK либо 401 UNAUTHORIZED.")
    public Map<String, Object> verify(
            @CookieValue(value = EmulatorSessionService.COOKIE_NAME, required = false) String sessionId,
            @RequestHeader(value = AUTH, required = false) String authHeader) {
        if (sessions.isValidSession(sessionId) || sessions.isAdminBearer(authHeader)) {
            return Map.of("status", "ok");
        }
        throw new AppException(ErrorCode.UNAUTHORIZED, "Требуется авторизация администратора");
    }

    @PostMapping("/api/v1/admin/emulators/logout")
    @Operation(
            summary = "Завершить cookie-сессию эмуляторов",
            description = "Инвалидирует skycare_emu_session в памяти и возвращает просроченную Set-Cookie.")
    public Map<String, Object> logout(
            @CookieValue(value = EmulatorSessionService.COOKIE_NAME, required = false) String sessionId,
            HttpServletResponse response) {
        sessions.invalidate(sessionId);
        ResponseCookie expired = ResponseCookie.from(EmulatorSessionService.COOKIE_NAME, "")
                .path(EmulatorSessionService.COOKIE_PATH)
                .httpOnly(true)
                .sameSite("Lax")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, expired.toString());
        return Map.of("status", "ok");
    }
}
