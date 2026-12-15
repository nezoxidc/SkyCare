package ru.skycare.caseflow.web;

import ru.skycare.auth.domain.Role;
import ru.skycare.entitlement.domain.ServiceType;

/** Какая партнёрская роль обслуживает какой вид услуги. Одно место, одна таблица. */
final class PartnerRoles {
    private PartnerRoles() {}

    static Role of(ServiceType type) {
        return switch (type) {
            case HOTEL -> Role.HOTEL;
            case TRANSFER -> Role.DRIVER;
            case BAGGAGE -> Role.STORAGE;
        };
    }
}
