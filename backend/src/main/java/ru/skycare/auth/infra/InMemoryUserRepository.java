package ru.skycare.auth.infra;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;
import ru.skycare.auth.domain.User;
import ru.skycare.auth.domain.UserRepository;

@Repository
public class InMemoryUserRepository implements UserRepository {
    private final Map<String, User> byLogin = new ConcurrentHashMap<>();

    @Override
    public Optional<User> findByLogin(String login) {
        return Optional.ofNullable(byLogin.get(login));
    }

    @Override
    public void save(User user) {
        byLogin.put(user.login(), user);
    }
}
