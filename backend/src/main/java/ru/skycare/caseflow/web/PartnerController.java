package ru.skycare.caseflow.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.User;
import ru.skycare.caseflow.application.ServiceOrderService;
import ru.skycare.caseflow.application.VerifyService;
import ru.skycare.caseflow.domain.ServiceOrder;

/** Операции партнёров у стойки: проверить право, отметить оказание, закрыть услугу. */
@RestController
@Tag(name = "Партнёры", description = "Проверка и оказание услуг у стойки партнёра")
public class PartnerController {
    private static final String AUTH = "Authorization";

    private final AccessControl access;
    private final VerifyService verifier;
    private final ServiceOrderService orders;
    private final CaseMapper mapper;

    public PartnerController(AccessControl access, VerifyService verifier, ServiceOrderService orders,
                             CaseMapper mapper) {
        this.access = access;
        this.verifier = verifier;
        this.orders = orders;
        this.mapper = mapper;
    }

    @PostMapping("/api/v1/verify")
    @Operation(summary = "Проверить право у стойки партнёра", description = "Ничего не меняет. Роль зависит от service_type: hotel, driver или storage. Результат всегда HTTP 200, решение в поле decision (allow, deny).")
    public VerifyResponse verify(@RequestHeader(value = AUTH, required = false) String header,
                                 @Valid @RequestBody VerifyRequest req) {
        User user = access.require(header, PartnerRoles.of(req.serviceType()));
        return mapper.toResponse(verifier.verify(req.barcode(), req.serviceType(), req.checkpoint(), user.login()));
    }

    @PostMapping("/api/v1/services/{serviceId}/redeem")
    @Operation(summary = "Зафиксировать оказание услуги", description = "Роль партнёра по типу услуги. Ошибки: 404, 409 ALREADY_REDEEMED, 409 SERVICE_CANCELLED, 409 INVALID_STATE. Поля actor и note пока игнорируются: актором пишется логин.")
    public ServiceResponse redeem(@RequestHeader(value = AUTH, required = false) String header,
                                  @PathVariable("serviceId") String serviceId,
                                  @RequestBody(required = false) RedeemRequest req) {
        User user = access.authenticate(header);
        ServiceOrder order = orders.get(serviceId);
        access.requireRole(user, PartnerRoles.of(order.serviceType()));
        String checkpoint = req == null ? null : req.checkpoint();
        return mapper.toResponse(orders.redeem(serviceId, checkpoint, user.login()));
    }

    @PostMapping("/api/v1/services/{serviceId}/complete")
    @Operation(summary = "Закрыть услугу", description = "Роль партнёра по типу услуги. Только после redeem. Ошибки: 404, 409 INVALID_STATE, 409 SERVICE_CANCELLED, 409 ALREADY_REDEEMED.")
    public ServiceResponse complete(@RequestHeader(value = AUTH, required = false) String header,
                                    @PathVariable("serviceId") String serviceId) {
        User user = access.authenticate(header);
        ServiceOrder order = orders.get(serviceId);
        access.requireRole(user, PartnerRoles.of(order.serviceType()));
        return mapper.toResponse(orders.complete(serviceId, user.login()));
    }
}
