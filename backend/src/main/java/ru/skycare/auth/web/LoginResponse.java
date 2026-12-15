package ru.skycare.auth.web;

import ru.skycare.auth.application.AuthService;
import ru.skycare.auth.domain.Role;

public record LoginResponse(String accessToken, String tokenType, Role role, String displayName, String partnerId) {

    static LoginResponse from(AuthService.Session s) {
        return new LoginResponse(s.accessToken(), "bearer", s.user().role(), s.user().displayName(),
                s.user().partnerId());
    }
}
