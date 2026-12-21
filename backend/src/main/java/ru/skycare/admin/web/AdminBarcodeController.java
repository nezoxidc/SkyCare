package ru.skycare.admin.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.admin.application.BarcodeProxyClient;
import ru.skycare.admin.application.EmulatorSessionService;
import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

/** Админ-прокси генерации штрихкодов (PDF417 / QR / Aztec) из эмулятора. */
@RestController
@Tag(name = "Администрирование", description = "Доступ к эмуляторам, статус каналов уведомлений и генерация штрихкодов (строго admin)")
public class AdminBarcodeController {
    private static final String AUTH = "Authorization";
    private static final Set<String> ALLOWED_FORMATS = Set.of("pdf417", "qr", "aztec");
    private static final int MAX_DATA_LENGTH = 1024;

    private final EmulatorSessionService sessions;
    private final BarcodeProxyClient barcodeProxy;

    public AdminBarcodeController(EmulatorSessionService sessions, BarcodeProxyClient barcodeProxy) {
        this.sessions = sessions;
        this.barcodeProxy = barcodeProxy;
    }

    @GetMapping(value = "/api/v1/admin/barcodes/render", produces = MediaType.IMAGE_PNG_VALUE)
    @Operation(
            summary = "Сгенерировать PNG-штрихкод (PDF417, QR, Aztec)",
            description = "Требует Bearer-токен роли admin либо валидную cookie skycare_emu_session. Проксирует запрос в эмулятор /api/barcodes/render.")
    public ResponseEntity<byte[]> render(
            @CookieValue(value = EmulatorSessionService.COOKIE_NAME, required = false) String sessionId,
            @RequestHeader(value = AUTH, required = false) String authHeader,
            @RequestParam(value = "format", defaultValue = "pdf417") String format,
            @RequestParam(value = "data", defaultValue = "") String data) {
        requireAdminBearerOrCookie(authHeader, sessionId);

        String normFormat = format == null ? "" : format.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_FORMATS.contains(normFormat)) {
            throw new AppException(ErrorCode.BAD_REQUEST,
                    "Неподдерживаемый формат штрихкода: допустимы pdf417, qr, aztec",
                    Map.of("format", "ожидается pdf417, qr или aztec"));
        }
        if (data == null || data.isBlank()) {
            throw new AppException(ErrorCode.BAD_REQUEST,
                    "Параметр data не должен быть пустым",
                    Map.of("data", "обязательная непустая строка"));
        }
        if (data.length() > MAX_DATA_LENGTH) {
            throw new AppException(ErrorCode.BAD_REQUEST,
                    "Параметр data превышает лимит " + MAX_DATA_LENGTH + " символов",
                    Map.of("data", "максимум " + MAX_DATA_LENGTH + " символов"));
        }

        byte[] png = barcodeProxy.renderPng(normFormat, data);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.noStore())
                .body(png);
    }

    private void requireAdminBearerOrCookie(String authHeader, String sessionId) {
        if (sessions.isValidSession(sessionId)) {
            return;
        }
        Optional<User> bearerUser = sessions.findBearerUser(authHeader);
        if (bearerUser.isPresent()) {
            if (bearerUser.get().role() == Role.ADMIN) {
                return;
            }
            throw new AppException(ErrorCode.FORBIDDEN,
                    "Операция доступна строго роли admin (текущая роль: " + bearerUser.get().role().value() + ")");
        }
        throw new AppException(ErrorCode.UNAUTHORIZED, "Требуется авторизация администратора");
    }
}
