package ru.skycare.system.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.system.application.DatabaseHealthProbe;

@RestController
@Tag(name = "Служебные", description = "Состояние сервиса и БД")
public class HealthController {
    private static final String VERSION = "0.3.0-mvp";
    private final DatabaseHealthProbe dbProbe;

    public HealthController(DatabaseHealthProbe dbProbe) {
        this.dbProbe = dbProbe;
    }

    @GetMapping({"/health", "/api/v1/health"})
    @Operation(summary = "Состояние сервиса", description = "Открытый метод.")
    public HealthResponse health() {
        DatabaseHealthProbe.Result db = dbProbe.check();
        return new HealthResponse("ok", VERSION, db.mode());
    }

    @GetMapping("/health/db")
    @Operation(summary = "Состояние PostgreSQL", description = "Проверяет подключение и наличие всех 10 таблиц схем dictionaries и data.")
    public ResponseEntity<HealthResponse> healthDb() {
        DatabaseHealthProbe.Result db = dbProbe.check();
        HealthResponse body = new HealthResponse(db.up() ? "ok" : "error", VERSION, db.mode());
        return ResponseEntity.status(db.up() ? 200 : 503).body(body);
    }
}
