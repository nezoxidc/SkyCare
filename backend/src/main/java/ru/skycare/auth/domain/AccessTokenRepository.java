package ru.skycare.auth.domain;

import java.util.Optional;

public interface AccessTokenRepository {
    void save(String token, User user);

    Optional<User> find(String token);
}
