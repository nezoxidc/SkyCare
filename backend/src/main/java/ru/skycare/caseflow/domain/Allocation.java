package ru.skycare.caseflow.domain;

import ru.skycare.common.ReasonCode;

/**
 * Итог попытки партнёра выделить ресурс (номер, место, ячейку): либо выдано, либо нужен сотрудник.
 * resourceRef — непрозрачная ссылка на занятый ресурс, по ней партнёр вернёт его при отмене.
 */
public record Allocation(boolean manualRequired, String providerId, String providerName, String providerAddress,
                         String reference, String resourceRef, ReasonCode reasonCode, String note) {

    public static Allocation issued(String providerId, String providerName, String providerAddress,
                                    String reference, String resourceRef, String note) {
        return new Allocation(false, providerId, providerName, providerAddress, reference, resourceRef, null, note);
    }

    public static Allocation manualRequired(ReasonCode reason, String note) {
        return new Allocation(true, null, null, null, null, null, reason, note);
    }
}
