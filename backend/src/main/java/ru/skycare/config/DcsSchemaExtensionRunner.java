package ru.skycare.config;

import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * При старте с живой PostgreSQL безопасно добавляет недостающие nullable-колонки и частичные
 * уникальные индексы в таблицы passengers и boarding_passes (ADD COLUMN IF NOT EXISTS).
 * Не трогает существующие данные и не конфликтует с общей схемой команды.
 */
@Component
@Order(0)
public class DcsSchemaExtensionRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DcsSchemaExtensionRunner.class);

    private final ObjectProvider<JdbcTemplate> jdbcProvider;
    private final boolean enabled;

    public DcsSchemaExtensionRunner(
            ObjectProvider<JdbcTemplate> jdbcProvider,
            @Value("${skycare.db.auto-extend-schema:true}") boolean enabled) {
        this.jdbcProvider = jdbcProvider;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (!enabled) {
            return;
        }
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            return;
        }
        ClassPathResource res = new ClassPathResource("db/dcs_schema_extension.sql");
        String sql = res.getContentAsString(StandardCharsets.UTF_8);
        int executed = 0;
        for (String rawStmt : sql.split(";")) {
            String stmt = rawStmt.replaceAll("(?m)^--.*$", "").trim();
            if (!stmt.isEmpty()) {
                jdbc.execute(stmt);
                executed++;
            }
        }
        log.info("DCS schema extension verified ({} idempotent DDL statements).", executed);
    }
}
