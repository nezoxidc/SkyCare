package ru.skycare.auth.application;

import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.skycare.auth.domain.AccessTokenRepository;
import ru.skycare.auth.domain.User;
import ru.skycare.auth.domain.UserRepository;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

@Service
public class AuthService {

    public record Session(String accessToken, User user) {}

    private final UserRepository users;
    private final AccessTokenRepository tokens;

    public AuthService(UserRepository users, AccessTokenRepository tokens) {
        this.users = users;
        this.tokens = tokens;
    }

    public Session login(String login, String password) {
        User user = users.findByLogin(login).filter(u -> u.password().equals(password))
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHORIZED, "Неверный логин или пароль"));
        String token = UUID.randomUUID().toString();
        tokens.save(token, user);
        return new Session(token, user);
    }
}
