package ru.skycare.dcs.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.dcs.application.DcsIngestService;
import ru.skycare.dcs.application.DcsIngestSettings;
import ru.skycare.dcs.domain.StoredCheckInPage;

/**
 * Шлюз приёма регистраций пассажиров (посадочных талонов) от внешних поставщиков DCS (S7 / Astra DCS / Leonardo).
 * Загрузка расписания рейсов идёт через FlightController (/api/v1/flights, /api/v1/flights/import) от поставщика DCS.
 */
@RestController
@Tag(name = "Интеграция с DCS", description = "Приём потока регистраций пассажиров (посадочных талонов) от DCS.")
public class DcsIngestController {
    private static final String AUTH = "Authorization";
    private static final String API_KEY = "X-Api-Key";

    private final AccessControl access;
    private final DcsIngestService ingest;
    private final DcsIngestSettings settings;

    public DcsIngestController(AccessControl access, DcsIngestService ingest, DcsIngestSettings settings) {
        this.access = access;
        this.ingest = ingest;
        this.settings = settings;
    }

    @PostMapping("/api/v1/integrations/dcs/check-ins")
    @Operation(
            summary = "Принять событие регистрации пассажира (посадочный талон)",
            description = "Валидирует входящий JSON и сохраняет посадочный талон в data.passes (PostgreSQL). Рейс должен быть предварительно загружен поставщиком DCS (иначе 404 FLIGHT_NOT_FOUND). При дубле возвращает 409 DUPLICATE_CHECK_IN.")
    public StoredCheckInResponse ingestCheckIn(
            @RequestHeader(value = AUTH, required = false) String authHeader,
            @RequestHeader(value = API_KEY, required = false) String apiKey,
            @Valid @RequestBody IngestCheckInRequest req) {
        requireProviderAccess(authHeader, apiKey);
        return StoredCheckInResponse.from(ingest.ingestCheckIn(req.toDomain()));
    }

    @PostMapping("/api/v1/integrations/dcs/check-ins/batch")
    @Operation(
            summary = "Пакетный приём событий регистрации",
            description = "Принимает массив регистраций пассажиров на уже загруженные рейсы, возвращает число принятых, дублей и ошибок.")
    public DcsIngestService.BatchSummary ingestCheckInsBatch(
            @RequestHeader(value = AUTH, required = false) String authHeader,
            @RequestHeader(value = API_KEY, required = false) String apiKey,
            @Valid @RequestBody IngestCheckInBatchRequest req) {
        requireProviderAccess(authHeader, apiKey);
        return ingest.ingestCheckInsBatch(req.checkIns().stream().map(IngestCheckInRequest::toDomain).toList());
    }

    @GetMapping("/api/v1/integrations/dcs/stats")
    @Operation(
            summary = "Статистика принятых данных в PostgreSQL",
            description = "Открытый мониторинг: количество пассажиров, рейсов, регистраций и отклонённых дублей в БД.")
    public IngestStatsResponse stats() {
        return IngestStatsResponse.from(ingest.stats());
    }

    @GetMapping("/api/v1/integrations/dcs/check-ins")
    @Operation(
            summary = "Поиск и список принятых регистраций",
            description = "Серверный поиск (q по pnr, ФИО, телефону, рейсу, месту и дате вылета МСК) и пагинация (offset, limit 1..500, по умолчанию 50) по всем посадочным талонам в data.passes с заголовками X-Total-Count и X-Has-More. Доступ: Bearer (airline_staff, admin, dcs_provider, passenger_terminal) или X-Api-Key.")
    public ResponseEntity<List<StoredCheckInResponse>> latest(
            @RequestHeader(value = AUTH, required = false) String authHeader,
            @RequestHeader(value = API_KEY, required = false) String apiKey,
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "offset", defaultValue = "0") int offset,
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        requireReadAccess(authHeader, apiKey);
        StoredCheckInPage page = ingest.searchCheckIns(q, offset, limit);
        List<StoredCheckInResponse> body = page.items().stream().map(StoredCheckInResponse::from).toList();
        return ResponseEntity.ok()
                .header("X-Total-Count", Long.toString(page.totalCount()))
                .header("X-Has-More", Boolean.toString(page.hasMore()))
                .body(body);
    }

    private void requireProviderAccess(String authHeader, String apiKey) {
        if (apiKey != null && !apiKey.isBlank() && apiKey.equals(settings.apiKey())) {
            return;
        }
        access.require(authHeader, Role.DCS_PROVIDER, Role.AIRLINE_STAFF);
    }

    private void requireReadAccess(String authHeader, String apiKey) {
        if (apiKey != null && !apiKey.isBlank() && apiKey.equals(settings.apiKey())) {
            return;
        }
        access.require(authHeader, Role.DCS_PROVIDER, Role.AIRLINE_STAFF, Role.PASSENGER_TERMINAL);
    }
}
