package ru.skycare.journal.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.common.web.RequestParams;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.journal.application.JournalService;

@RestController
@Tag(name = "Авиакомпания", description = "Рейсы, задержки, журнал, отчёты")
public class JournalController {
    private final AccessControl access;
    private final JournalService journal;

    public JournalController(AccessControl access, JournalService journal) {
        this.access = access;
        this.journal = journal;
    }

    @GetMapping("/api/v1/journal")
    @Operation(summary = "Журнал событий", description = "Роль: airline_staff. Новые записи сверху; limit по умолчанию 100.")
    public List<JournalEntryResponse> journal(
            @RequestHeader(value = "Authorization", required = false) String header,
            @RequestParam(value = "flight_id", required = false) String flightId,
            @RequestParam(value = "service_type", required = false) String serviceType,
            @RequestParam(value = "limit", required = false) Integer limit) {
        access.require(header, Role.AIRLINE_STAFF);
        ServiceType type = RequestParams.enumValue(ServiceType.class, serviceType, "service_type");
        return journal.query(flightId, type, limit).stream().map(JournalEntryResponse::from).toList();
    }
}
