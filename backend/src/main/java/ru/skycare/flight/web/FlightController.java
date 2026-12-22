package ru.skycare.flight.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.common.web.RequestParams;
import ru.skycare.flight.application.FlightPassenger;
import ru.skycare.flight.application.FlightPassengerLookup;
import ru.skycare.flight.application.FlightService;
import ru.skycare.flight.domain.FlightFilter;
import ru.skycare.flight.domain.FlightPage;
import ru.skycare.flight.domain.FlightSearchQuery;
import ru.skycare.flight.domain.FlightStatus;

@RestController
@Tag(name = "Авиакомпания", description = "Загрузка расписания рейсов (DCS), ввод задержек (строго сотрудник авиакомпании), журнал, отчёты")
public class FlightController {
    private static final String AUTH = "Authorization";
    private static final String API_KEY = "X-Api-Key";

    private final AccessControl access;
    private final FlightService flights;
    private final FlightMapper mapper;
    private final FlightPassengerLookup passengerLookup;
    private final String dcsApiKey;

    public FlightController(AccessControl access,
                            FlightService flights,
                            FlightMapper mapper,
                            FlightPassengerLookup passengerLookup,
                            @Value("${skycare.dcs.api-key}") String dcsApiKey) {
        this.access = access;
        this.flights = flights;
        this.mapper = mapper;
        this.passengerLookup = passengerLookup;
        this.dcsApiKey = dcsApiKey;
    }

    @GetMapping("/api/v1/flights/calendar")
    @Operation(summary = "Календарь предстоящих рейсов по датам (МСК)", description = "Роли: airline_staff, admin (просмотр). Возвращает сводку по дням (date, total_flights, delayed_flights) в окне (nowMsk, nowMsk + days], по умолчанию 90 дней (1..120).")
    public List<FlightCalendarDayResponse> calendar(@RequestHeader(value = AUTH, required = false) String header,
                                                    @RequestParam(value = "days", defaultValue = "90") int days) {
        access.require(header, Role.AIRLINE_STAFF);
        return flights.calendar(days).stream()
                .map(FlightCalendarDayResponse::from)
                .toList();
    }

    @GetMapping("/api/v1/flights")
    @Operation(summary = "Список рейсов", description = "Роли: airline_staff, admin (просмотр). Без date/from_date/to_date/q/page/size возвращает ближайшие рейсы в 48-часовом окне (МСК). При передаче date, from_date, to_date, q, page или size выполняет постраничный поиск по всем предстоящим рейсам без ограничения 48ч и возвращает заголовки X-Total-Count и X-Has-More.")
    public ResponseEntity<List<FlightResponse>> list(@RequestHeader(value = AUTH, required = false) String header,
                                                     @RequestParam(value = "date", required = false) String date,
                                                     @RequestParam(value = "from_date", required = false) String fromDate,
                                                     @RequestParam(value = "to_date", required = false) String toDate,
                                                     @RequestParam(value = "status", required = false) String status,
                                                     @RequestParam(value = "airport", required = false) String airport,
                                                     @RequestParam(value = "q", required = false) String q,
                                                     @RequestParam(value = "page", required = false) Integer page,
                                                     @RequestParam(value = "size", required = false) Integer size) {
        access.require(header, Role.AIRLINE_STAFF);
        LocalDate parsedDate = RequestParams.date(date);
        LocalDate parsedFrom = RequestParams.date(fromDate);
        LocalDate parsedTo = RequestParams.date(toDate);
        FlightStatus parsedStatus = RequestParams.enumValue(FlightStatus.class, status, "status");
        boolean hasQuery = q != null && !q.isBlank();
        boolean extended = parsedDate != null || parsedFrom != null || parsedTo != null
                || hasQuery || page != null || size != null;
        if (!extended) {
            FlightFilter filter = new FlightFilter(null, parsedStatus, airport);
            List<FlightResponse> body = flights.list(filter).stream().map(mapper::toResponse).toList();
            return ResponseEntity.ok()
                    .header("X-Total-Count", Integer.toString(body.size()))
                    .header("X-Has-More", "false")
                    .body(body);
        }
        int resolvedPage = page == null ? 0 : Math.max(0, page);
        int resolvedSize = size == null ? FlightSearchQuery.DEFAULT_SIZE
                : Math.max(1, Math.min(size, FlightSearchQuery.MAX_SIZE));
        FlightPage result = flights.search(new FlightSearchQuery(
                parsedDate, parsedFrom, parsedTo, parsedStatus, airport, q, resolvedPage, resolvedSize));
        List<FlightResponse> body = result.items().stream().map(mapper::toResponse).toList();
        return ResponseEntity.ok()
                .header("X-Total-Count", Long.toString(result.totalCount()))
                .header("X-Has-More", Boolean.toString(result.hasMore()))
                .body(body);
    }

    @GetMapping("/api/v1/flights/{flightId}")
    @Operation(summary = "Получить рейс", description = "Роли: airline_staff, admin (просмотр). Ошибка: 404 FLIGHT_NOT_FOUND.")
    public FlightResponse get(@RequestHeader(value = AUTH, required = false) String header,
                              @PathVariable("flightId") String flightId) {
        access.require(header, Role.AIRLINE_STAFF);
        return mapper.toResponse(flights.get(flightId));
    }

    @GetMapping("/api/v1/flights/{flightId}/passengers")
    @Operation(summary = "Список пассажиров рейса", description = "Роли: airline_staff, admin. Возвращает зарегистрированных пассажиров (посадочные талоны из data.passes) со статусом обращения, отсортированных по месту (seat ASC). Ошибка: 404 FLIGHT_NOT_FOUND.")
    public List<FlightPassenger> passengers(@RequestHeader(value = AUTH, required = false) String header,
                                            @PathVariable("flightId") String flightId) {
        access.require(header, Role.AIRLINE_STAFF);
        return passengerLookup.findForFlight(flights.get(flightId));
    }

    @PostMapping("/api/v1/flights")
    @Operation(summary = "Загрузить/добавить рейс", description = "СТРОГО поставщик DCS (X-Api-Key или Bearer с ролью dcs_provider). airline_staff, admin и passenger_terminal получают 403 FORBIDDEN.")
    public FlightResponse create(@RequestHeader(value = AUTH, required = false) String header,
                                 @RequestHeader(value = API_KEY, required = false) String apiKey,
                                 @Valid @RequestBody CreateFlightRequest req) {
        String actor = requireDcsAccess(header, apiKey);
        return mapper.toResponse(flights.uploadFlight(
                req.carrier(), req.flightNumber(), req.flightDate(),
                req.origin(), req.destination(), req.scheduledDeparture(), req.actualDeparture(),
                actor));
    }

    @PostMapping("/api/v1/flights/import")
    @Operation(summary = "Массовая загрузка расписания рейсов", description = "СТРОГО поставщик DCS (X-Api-Key или Bearer с ролью dcs_provider). Принимает пакет рейсов JSON и сохраняет в data.flights.")
    public ImportFlightsResponse importSchedule(@RequestHeader(value = AUTH, required = false) String header,
                                                @RequestHeader(value = API_KEY, required = false) String apiKey,
                                                @Valid @RequestBody ImportFlightsRequest req) {
        String actor = requireDcsAccess(header, apiKey);
        int count = flights.importFlights(
                req.flights().stream().map(CreateFlightRequest::toItem).toList(),
                actor);
        return new ImportFlightsResponse("imported", count, actor);
    }

    @PatchMapping("/api/v1/flights/{flightId}/delay")
    @Operation(summary = "Ввести фактический вылет", description = "СТРОГО роль airline_staff (сотрудник авиакомпании). Пересчитывает права: ещё не оказанные услуги, ставшие неположенными, снимаются с причиной DELAY_REDUCED. Ошибки: 401 UNAUTHORIZED, 403 FORBIDDEN, 404 FLIGHT_NOT_FOUND, 422 INVALID_DELAY.")
    public FlightResponse updateDelay(@RequestHeader(value = AUTH, required = false) String header,
                                      @PathVariable("flightId") String flightId,
                                      @Valid @RequestBody DelayRequest req) {
        User user = access.requireStrict(header, Role.AIRLINE_STAFF);
        return mapper.toResponse(flights.updateDelay(flightId, req.actualDeparture(), req.source(),
                req.comment(), user.login()));
    }

    private String requireDcsAccess(String authHeader, String apiKey) {
        if (apiKey != null && !apiKey.isBlank()) {
            if (dcsApiKey != null && !dcsApiKey.isBlank() && apiKey.equals(dcsApiKey)) {
                return "dcs";
            }
            throw new AppException(ErrorCode.UNAUTHORIZED, "Недействительный API-ключ DCS");
        }
        User user = access.requireStrict(authHeader, Role.DCS_PROVIDER);
        return user.login();
    }
}
