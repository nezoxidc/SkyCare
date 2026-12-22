package ru.skycare.caseflow.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.caseflow.application.CaseAccessService;
import ru.skycare.caseflow.application.CaseQueryService;
import ru.skycare.caseflow.application.ScanService;

@RestController
@Tag(name = "Пассажир и терминал", description = "Скан талона, обращение и услуги пассажира")
public class CaseController {
    private static final String AUTH = "Authorization";

    private final AccessControl access;
    private final CaseAccessService caseAccess;
    private final ScanService scans;
    private final CaseQueryService query;
    private final CaseMapper mapper;

    public CaseController(AccessControl access, CaseAccessService caseAccess, ScanService scans,
                          CaseQueryService query, CaseMapper mapper) {
        this.access = access;
        this.caseAccess = caseAccess;
        this.scans = scans;
        this.query = query;
        this.mapper = mapper;
    }

    @PostMapping("/api/v1/scan")
    @Operation(summary = "Скан талона: открыть обращение и получить права", description = "Роль: passenger_terminal. Повторный скан того же талона возвращает то же обращение с НОВЫМ case_token (старый перестаёт действовать). Ошибки: 404 FLIGHT_NOT_FOUND, 422 BCBP_INVALID.")
    public CaseResponse scan(@RequestHeader(value = AUTH, required = false) String header,
                             @Valid @RequestBody ScanRequest req) {
        access.require(header, Role.PASSENGER_TERMINAL);
        return mapper.toResponse(scans.scan(req.barcode()));
    }

    @PostMapping("/api/v1/scan/booking")
    @Operation(summary = "Вход по коду брони (PNR) и фамилии: открыть обращение и получить права", description = "Роль: passenger_terminal. Находит актуальную регистрацию пассажира по коду бронирования (PNR) и фамилии и открывает его обращение. Если у обращения уже есть действующий case_token, он переиспользуется (для совместной работы веб-кабинета и Telegram-бота); при истечении срока выпускается новый. Ошибки: 400 BAD_REQUEST, 404 PASSENGER_NOT_IN_DCS, 404 FLIGHT_NOT_FOUND.")
    public CaseResponse scanByBooking(@RequestHeader(value = AUTH, required = false) String header,
                                      @Valid @RequestBody BookingScanRequest req) {
        access.require(header, Role.PASSENGER_TERMINAL);
        return mapper.toResponse(scans.scanByBooking(req.pnr(), req.lastName()));
    }

    @GetMapping("/api/v1/cases/{caseId}")
    @Operation(summary = "Получить обращение", description = "Доступ: case_token этого обращения либо airline_staff. Права пересчитываются при каждом чтении: они зависят от текущей задержки. Ошибки: 401, 403 (чужое обращение), 404 CASE_NOT_FOUND, 410 CASE_EXPIRED.")
    public CaseResponse get(@RequestHeader(value = AUTH, required = false) String header,
                            @PathVariable("caseId") String caseId) {
        caseAccess.requireAccess(header, caseId);
        return mapper.toResponse(query.details(caseId));
    }
}
