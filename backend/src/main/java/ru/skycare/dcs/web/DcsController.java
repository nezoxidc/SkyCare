package ru.skycare.dcs.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.common.web.RequestParams;
import ru.skycare.dcs.application.DcsService;

@RestController
@Tag(name = "Интеграция с DCS", description = "Сведения о зарегистрированных пассажирах из систем DCS (Astra DCS / Leonardo)")
public class DcsController {
    private static final String AUTH = "Authorization";

    private final AccessControl access;
    private final DcsService dcs;

    public DcsController(AccessControl access, DcsService dcs) {
        this.access = access;
        this.dcs = dcs;
    }

    @GetMapping("/api/v1/dcs/flights/{flightNumber}/manifest")
    @Operation(
            summary = "Манифест зарегистрированных пассажиров из DCS",
            description = "Роль: airline_staff (или admin). Показывает пассажиров, зарегистрированных на рейс в подключённой DCS (в профиле demo — заглушка Astra DCS / Leonardo).")
    public List<DcsPassengerResponse> manifest(
            @RequestHeader(value = AUTH, required = false) String header,
            @PathVariable("flightNumber") String flightNumber,
            @RequestParam(value = "date", required = false) String date) {
        access.require(header, Role.AIRLINE_STAFF);
        LocalDate day = RequestParams.requireDate(date, "date");
        return dcs.manifest(flightNumber, day).stream().map(DcsPassengerResponse::from).toList();
    }
}
