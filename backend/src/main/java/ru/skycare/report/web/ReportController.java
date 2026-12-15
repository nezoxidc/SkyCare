package ru.skycare.report.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.report.application.ReportService;
import ru.skycare.report.domain.OperationsSnapshot;

@RestController
@Tag(name = "Авиакомпания", description = "Рейсы, задержки, журнал, отчёты")
public class ReportController {
    private final AccessControl access;
    private final ReportService reports;

    public ReportController(AccessControl access, ReportService reports) {
        this.access = access;
        this.reports = reports;
    }

    @GetMapping("/api/v1/reports/summary")
    @Operation(summary = "Сводка", description = "Роль: airline_staff. Выдано включает уже оказанные; снятые и ожидающие сотрудника в него не входят.")
    public SummaryResponse summary(@RequestHeader(value = "Authorization", required = false) String header) {
        access.require(header, Role.AIRLINE_STAFF);
        return SummaryResponse.from(reports.summary());
    }

    @GetMapping("/api/v1/reports/operations")
    @Operation(summary = "Операционная сводка партнёров из PostgreSQL",
            description = "Возвращает реальные отели, брони, трансферы, ячейки хранения и статистику услуг из схем data и dictionaries.")
    public OperationsSnapshot operations(@RequestHeader(value = "Authorization", required = false) String header) {
        access.require(header, Role.AIRLINE_STAFF, Role.HOTEL, Role.DRIVER, Role.STORAGE);
        return reports.operations();
    }
}
