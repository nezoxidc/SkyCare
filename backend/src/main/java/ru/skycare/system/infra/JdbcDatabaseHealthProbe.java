package ru.skycare.system.infra;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import ru.skycare.system.application.DatabaseHealthProbe;

@Component
public class JdbcDatabaseHealthProbe implements DatabaseHealthProbe {
    private static final int EXPECTED_TABLES = 10;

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
            Integer tables = jdbc.get().queryForObject(
                    """
                    SELECT COUNT(*) FROM information_schema.tables
                    WHERE (table_schema = 'dictionaries' AND table_name IN ('airlines','airports','users','hotels','cells'))
                       OR (table_schema = 'data' AND table_name IN ('flights','delays','passes','transfers','baggage'))
                    """,
                    Integer.class);
            boolean ok = Integer.valueOf(EXPECTED_TABLES).equals(tables);
            return new Result(ok, ok
                    ? "postgresql (10/10 tables)"
                    : "postgresql schema mismatch (" + tables + "/" + EXPECTED_TABLES + " tables)");
        } catch (Exception e) {
            return new Result(false, "postgresql error: " + e.getMessage());
        }
    }
}
