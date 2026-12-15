package ru.skycare.dcs.domain;

import java.time.LocalDate;

/** Пассажир, переданный поставщиком DCS (S7 / Astra DCS / Leonardo). */
public record IngestPassenger(
        String externalId,
        String surname,
        String givenName,
        String patronymic,
        LocalDate birthDate,
        String gender,
        String citizenship,
        String documentType,
        String documentNumber,
        String phone,
        String email
) {}
