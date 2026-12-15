package ru.skycare.auth.application;

import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import ru.skycare.auth.domain.AccessTokenRepository;
import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

/**
 * Аутентификация по заголовку Authorization и проверка ролей. ADMIN проходит везде.
 * TODO (раздел 3 TODO.md): заменить на Spring Security + JWT, проверки ролей — аннотациями на методах.
 */
@Service
public class AccessControl {
    private final AccessTokenRepository tokens;

    public AccessControl(AccessTokenRepository tokens) {
        this.tokens = tokens;
    }

    /** Достаёт токен из «Bearer xxx»; без токена — 401. */
    public String bearerToken(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7) || header.length() <= 7) {
            throw new AppException(ErrorCode.UNAUTHORIZED, "Нет или недействителен токен");
        }
        return header.substring(7).trim();
    }

    public Optional<User> findUser(String token) {
        return tokens.find(token);
    }

    public User authenticate(String header) {
        return findUser(bearerToken(header))
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHORIZED, "Нет или недействителен токен"));
    }

    public User require(String header, Role... roles) {
        return requireRole(authenticate(header), roles);
    }

    public User requireRole(User user, Role... roles) {
        if (user.role() != Role.ADMIN && !List.of(roles).contains(user.role())) {
            throw new AppException(ErrorCode.FORBIDDEN, "Роль " + user.role().value() + " не имеет права на операцию");
        }
        return user;
    }

    /** Строгая проверка роли БЕЗ обхода для ADMIN (например, загрузка/изменение рейсов — только сотрудник авиакомпании). */
    public User requireStrict(String header, Role... roles) {
        User user = authenticate(header);
        if (!List.of(roles).contains(user.role())) {
            throw new AppException(ErrorCode.FORBIDDEN,
                    "Операция доступна строго ролям " + List.of(roles).stream().map(Role::value).toList()
                            + " (текущая роль: " + user.role().value() + ")");
        }
        return user;
    }
}
