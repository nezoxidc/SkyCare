package ru.skycare.system.infra;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import ru.skycare.system.application.DatabaseHealthProbe;

@Component
public class JdbcDatabaseHealthProbe implements DatabaseHealthProbe {
    private final Optional<JdbcTemplate> jdbc;

    public JdbcDatabaseHealthProbe(Optional<JdbcTemplate> jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Result check() {
        if (jdbc.isEmpty()) {
            return new Result(true, "memory (test/no-datasource)");
        }
        try {
            Integer one = jdbc.get().queryForObject("SELECT 1", Integer.class);
            return new Result(Integer.valueOf(1).equals(one), "postgresql");
        } catch (Exception e) {
            return new Result(false, "postgresql error: " + e.getMessage());
        }
    }
}
