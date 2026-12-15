package ru.skycare.auth.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.application.AuthService;

@RestController
@Tag(name = "Авторизация", description = "Вход и текущий пользователь")
public class AuthController {
    private final AuthService auth;
    private final AccessControl access;

    public AuthController(AuthService auth, AccessControl access) {
        this.auth = auth;
        this.access = access;
    }

    @PostMapping("/api/v1/auth/login")
    @Operation(summary = "Вход", description = "Открытый метод. Ошибки: 401 UNAUTHORIZED (неверный логин или пароль), 400 BAD_REQUEST.")
    public LoginResponse login(@Valid @RequestBody LoginRequest req) {
        return LoginResponse.from(auth.login(req.login(), req.password()));
    }

    @GetMapping("/api/v1/auth/me")
    @Operation(summary = "Текущий пользователь", description = "Любая роль. Ошибка: 401 UNAUTHORIZED.")
    public MeResponse me(@RequestHeader(value = "Authorization", required = false) String header) {
        return MeResponse.from(access.authenticate(header));
    }
}
