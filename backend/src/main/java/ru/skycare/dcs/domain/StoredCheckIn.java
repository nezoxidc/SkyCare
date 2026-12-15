package ru.skycare.dcs.domain;

import java.time.LocalDateTime;

/** Сохранённая запись регистрации (для ответа API и просмотра). */
public record StoredCheckIn(
        long id,
        String eventId,
        long flightId,
        long passengerId,
        String flightNumber,
        java.time.LocalDate flightDate,
        String origin,
        String destination,
        String surname,
        String givenName,
        String citizenship,
        String documentType,
        String documentNumber,
        String phone,
        String pnr,
        String seat,
        String compartment,
        String barcode,
        DcsProvider provider,
        LocalDateTime checkedInAt,
        LocalDateTime receivedAt
) {}
