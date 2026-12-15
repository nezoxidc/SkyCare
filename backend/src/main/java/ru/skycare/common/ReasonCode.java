package ru.skycare.common;

/** Причины и итоги: основание права, причина снятия, результат проверки партнёром. Общий для модулей справочник. */
public enum ReasonCode {
    // основание права (ФАП-82)
    FAP82_P99_HOTEL, FAP82_P99_TRANSFER, FAP82_BAGGAGE, NOT_ENTITLED,
    // причины ручного режима и снятия услуги
    NO_QUOTA, PARTNER_UNAVAILABLE, DELAY_REDUCED, PASSENGER_REFUSED,
    // результат проверки партнёром
    OK, READY_FOR_PICKUP, ALREADY_REDEEMED, ALREADY_COMPLETED, SERVICE_CANCELLED, MANUAL_REQUIRED, CASE_NOT_FOUND
}
