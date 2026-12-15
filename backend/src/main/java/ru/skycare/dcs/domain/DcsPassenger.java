package ru.skycare.dcs.domain;

import java.time.LocalDate;

/** Запись о зарегистрированном пассажире из системы DCS (источник истины по посадочному талону). */
public record DcsPassenger(
        String flightNumber,
        LocalDate flightDate,
        String surname,
        String givenName,
        String pnr,
        String seat,
        boolean checkedIn,
        DcsProvider provider
) {}
