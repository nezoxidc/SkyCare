package ru.skycare.entitlement.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.entitlement.application.EntitlementService;

@RestController
@Tag(name = "Служебные", description = "Состояние сервиса")
public class RulesController {
    private final EntitlementService entitlements;

    public RulesController(EntitlementService entitlements) {
        this.entitlements = entitlements;
    }

    /** Открытый метод: приложение показывает пассажиру пороги. */
    @GetMapping("/api/v1/rules")
    @Operation(summary = "Пороги ФАП-82", description = "Открытый метод: приложение показывает пассажиру пороги ожидания.")
    public RulesResponse rules() {
        return RulesResponse.from(entitlements.rules());
    }
}
