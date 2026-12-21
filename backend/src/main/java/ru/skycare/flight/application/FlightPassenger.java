package ru.skycare.flight.application;

import java.time.LocalDateTime;

/** Пассажир, зарегистрированный на рейс (с привязкой к активному обращению SkyCare при наличии). */
public record FlightPassenger(
        String fullName,
        String surname,
        String givenName,
        String pnr,
        String seat,
        String phone,
        String barcode,
        LocalDateTime checkedInAt,
        String caseId,
        String caseStatus
) {}
