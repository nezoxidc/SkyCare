package ru.skycare.auth.infra;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;
import ru.skycare.auth.domain.AccessTokenRepository;
import ru.skycare.auth.domain.User;

@Repository
public class InMemoryAccessTokenRepository implements AccessTokenRepository {
    private final Map<String, User> byToken = new ConcurrentHashMap<>();

    @Override
    public void save(String token, User user) {
        byToken.put(token, user);
    }

    @Override
    public Optional<User> find(String token) {
        return Optional.ofNullable(byToken.get(token));
    }
}
