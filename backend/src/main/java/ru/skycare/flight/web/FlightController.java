package ru.skycare.flight.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;
import ru.skycare.common.web.RequestParams;
import ru.skycare.flight.application.FlightService;
import ru.skycare.flight.domain.FlightFilter;
import ru.skycare.flight.domain.FlightStatus;

@RestController
@Tag(name = "Авиакомпания", description = "Рейсы, задержки, журнал, отчёты")
public class FlightController {
    private static final String AUTH = "Authorization";

    private final AccessControl access;
    private final FlightService flights;
    private final FlightMapper mapper;

    public FlightController(AccessControl access, FlightService flights, FlightMapper mapper) {
        this.access = access;
        this.flights = flights;
        this.mapper = mapper;
    }

    @GetMapping("/api/v1/flights")
    @Operation(summary = "Список рейсов", description = "Роль: airline_staff. Фильтры необязательны: date (ГГГГ-ММ-ДД), status (scheduled, delayed), airport (код IATA).")
    public List<FlightResponse> list(@RequestHeader(value = AUTH, required = false) String header,
                                     @RequestParam(value = "date", required = false) String date,
                                     @RequestParam(value = "status", required = false) String status,
                                     @RequestParam(value = "airport", required = false) String airport) {
        access.require(header, Role.AIRLINE_STAFF);
        FlightFilter filter = new FlightFilter(RequestParams.date(date),
                RequestParams.enumValue(FlightStatus.class, status, "status"), airport);
        return flights.list(filter).stream().map(mapper::toResponse).toList();
    }

    @GetMapping("/api/v1/flights/{flightId}")
    @Operation(summary = "Получить рейс", description = "Роль: airline_staff. Ошибка: 404 FLIGHT_NOT_FOUND.")
    public FlightResponse get(@RequestHeader(value = AUTH, required = false) String header,
                              @PathVariable("flightId") String flightId) {
        access.require(header, Role.AIRLINE_STAFF);
        return mapper.toResponse(flights.get(flightId));
    }

    @PatchMapping("/api/v1/flights/{flightId}/delay")
    @Operation(summary = "Ввести фактический вылет", description = "Роль: airline_staff. Пересчитывает права: ещё не оказанные услуги, ставшие неположенными, снимаются с причиной DELAY_REDUCED. Ошибки: 404 FLIGHT_NOT_FOUND, 422 INVALID_DELAY (раньше расписания).")
    public FlightResponse updateDelay(@RequestHeader(value = AUTH, required = false) String header,
                                      @PathVariable("flightId") String flightId,
                                      @Valid @RequestBody DelayRequest req) {
        User user = access.require(header, Role.AIRLINE_STAFF);
        return mapper.toResponse(flights.updateDelay(flightId, req.actualDeparture(), req.source(),
                req.comment(), user.login()));
    }
}
