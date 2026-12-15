package ru.skycare.caseflow.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.caseflow.application.CaseAccessService;
import ru.skycare.caseflow.application.OrderingService;

/** Услуги внутри обращения: заказ, «выдать всё», отказ. Доступ — по case_token либо у сотрудника АК. */
@RestController
@Tag(name = "Пассажир и терминал", description = "Скан талона, обращение и услуги пассажира")
public class OrderController {
    private static final String AUTH = "Authorization";

    private final CaseAccessService caseAccess;
    private final OrderingService ordering;
    private final CaseMapper mapper;

    public OrderController(CaseAccessService caseAccess, OrderingService ordering, CaseMapper mapper) {
        this.caseAccess = caseAccess;
        this.ordering = ordering;
        this.mapper = mapper;
    }

    @PostMapping("/api/v1/cases/{caseId}/services")
    @Operation(summary = "Заказать одну услугу", description = "Доступ: case_token этого обращения либо airline_staff. Если свободных номеров нет, вернётся услуга в статусе manual_required с reason_code NO_QUOTA. Ошибки: 409 NOT_ENTITLED, 409 ALREADY_ISSUED, 400 BAD_REQUEST.")
    public ServiceResponse order(@RequestHeader(value = AUTH, required = false) String header,
                                 @PathVariable("caseId") String caseId,
                                 @Valid @RequestBody OrderServiceRequest req) {
        String actor = caseAccess.requireAccess(header, caseId);
        return mapper.toResponse(ordering.order(caseId, req.serviceType(), actor));
    }

    @PostMapping("/api/v1/cases/{caseId}/services/issue-all")
    @Operation(summary = "Выдать всё положенное", description = "Доступ: case_token этого обращения либо airline_staff. Выдаёт только то, что положено и ещё не выдано; повторный вызов ничего не дублирует.")
    public CaseResponse issueAll(@RequestHeader(value = AUTH, required = false) String header,
                                 @PathVariable("caseId") String caseId) {
        String actor = caseAccess.requireAccess(header, caseId);
        return mapper.toResponse(ordering.issueAll(caseId, actor));
    }

    @DeleteMapping("/api/v1/cases/{caseId}/services/{serviceId}")
    @Operation(summary = "Отказаться от услуги", description = "Доступ: case_token этого обращения либо airline_staff. Ресурс (например, номер) возвращается партнёру. Ошибки: 404 SERVICE_NOT_FOUND, 409 SERVICE_CANCELLED, 409 ALREADY_REDEEMED.")
    public CaseResponse refuse(@RequestHeader(value = AUTH, required = false) String header,
                               @PathVariable("caseId") String caseId,
                               @PathVariable("serviceId") String serviceId) {
        String actor = caseAccess.requireAccess(header, caseId);
        return mapper.toResponse(ordering.refuse(caseId, serviceId, actor));
    }
}
