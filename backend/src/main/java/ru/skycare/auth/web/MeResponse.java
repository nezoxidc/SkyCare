package ru.skycare.auth.web;

import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;

public record MeResponse(String id, String login, Role role, String displayName, String partnerId) {

    static MeResponse from(User u) {
        return new MeResponse(u.id(), u.login(), u.role(), u.displayName(), u.partnerId());
    }
}
