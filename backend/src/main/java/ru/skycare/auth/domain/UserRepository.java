package ru.skycare.auth.domain;

import java.util.Optional;

public interface UserRepository {
    Optional<User> findByLogin(String login);

    void save(User user);
}
