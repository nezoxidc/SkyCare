package ru.skycare.dcs.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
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

/**
 * Шлюз приёма данных от внешних поставщиков DCS (имитация S7 / Astra DCS / Leonardo).
 * Принимает расписание рейсов и поток событий регистрации пассажиров, сохраняет в PostgreSQL.
 */
@RestController
@Tag(name = "Интеграция с DCS", description = "Приём рейсов и потока регистраций от поставщиков DCS (S7 / Astra DCS / Leonardo)")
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

    @PostMapping("/api/v1/integrations/dcs/flights")
    @Operation(
            summary = "Принять один рейс из расписания DCS",
            description = "Доступ: заголовок X-Api-Key либо Bearer-токен ролей dcs_provider / airline_staff / admin. Делает UPSERT по (flight_number, flight_date).")
    public Map<String, Object> ingestFlight(
            @RequestHeader(value = AUTH, required = false) String authHeader,
            @RequestHeader(value = API_KEY, required = false) String apiKey,
            @Valid @RequestBody IngestFlightRequest req) {
        requireProviderAccess(authHeader, apiKey);
        long id = ingest.ingestFlight(req.toDomain());
        return Map.of("status", "accepted", "flight_id", id, "flight_number", req.flightNumber(),
                "flight_date", req.flightDate().toString());
    }

    @PostMapping("/api/v1/integrations/dcs/flights/batch")
    @Operation(
            summary = "Пакетный приём расписания рейсов из DCS",
            description = "Принимает массив рейсов (например, расписание S7 на несколько месяцев вперёд) и вставляет в PostgreSQL одним batch-запросом.")
    public Map<String, Object> ingestFlightsBatch(
            @RequestHeader(value = AUTH, required = false) String authHeader,
            @RequestHeader(value = API_KEY, required = false) String apiKey,
            @Valid @RequestBody IngestFlightBatchRequest req) {
        requireProviderAccess(authHeader, apiKey);
        int saved = ingest.ingestFlightsBatch(req.flights().stream().map(IngestFlightRequest::toDomain).toList());
        return Map.of("status", "accepted", "saved_count", saved);
    }

    @PostMapping("/api/v1/integrations/dcs/check-ins")
    @Operation(
            summary = "Принять событие регистрации пассажира (посадочный талон)",
            description = "Валидирует входящий JSON, сохраняет пассажира, рейс (если передан) и факт регистрации в PostgreSQL. При дубле (event_id или flight+passenger) возвращает 409 DUPLICATE_CHECK_IN.")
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
            description = "Принимает массив регистраций, возвращает число принятых, дублей и ошибок валидации.")
    public DcsIngestService.BatchSummary ingestCheckInsBatch(
            @RequestHeader(value = AUTH, required = false) String authHeader,
            @RequestHeader(value = API_KEY, required = false) String apiKey,
            @Valid @RequestBody IngestCheckInBatchRequest req) {
        requireProviderAccess(authHeader, apiKey);
        return ingest.ingestCheckInsBatch(req.checkIns().stream().map(IngestCheckInRequest::toDomain).toList());
    }

    @GetMapping("/api/v1/integrations/dcs/stats")
    @Operation(
            summary = "Статистика принятых данных DCS в PostgreSQL",
            description = "Открытый мониторинг: количество пассажиров, рейсов, регистраций и отклонённых дублей в БД.")
    public IngestStatsResponse stats() {
        return IngestStatsResponse.from(ingest.stats());
    }

    @GetMapping("/api/v1/integrations/dcs/check-ins")
    @Operation(
            summary = "Последние принятые регистрации",
            description = "Возвращает последние N принятых посадочных талонов из БД (по умолчанию 25).")
    public List<StoredCheckInResponse> latest(
            @RequestHeader(value = AUTH, required = false) String authHeader,
            @RequestHeader(value = API_KEY, required = false) String apiKey,
            @RequestParam(value = "limit", defaultValue = "25") int limit) {
        requireProviderAccess(authHeader, apiKey);
        return ingest.latestCheckIns(limit).stream().map(StoredCheckInResponse::from).toList();
    }

    private void requireProviderAccess(String authHeader, String apiKey) {
        if (apiKey != null && !apiKey.isBlank() && apiKey.equals(settings.apiKey())) {
            return;
        }
        access.require(authHeader, Role.DCS_PROVIDER, Role.AIRLINE_STAFF);
    }
}
