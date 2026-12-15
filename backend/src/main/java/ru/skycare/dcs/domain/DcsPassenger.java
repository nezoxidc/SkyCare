package ru.skycare.dcs.domain;

import java.time.LocalDate;

/** Запись о зарегистрированном пассажире из системы DCS (включая номер телефона в посадочном). */
public record DcsPassenger(
        String flightNumber,
        LocalDate flightDate,
        String surname,
        String givenName,
        String pnr,
        String seat,
        boolean checkedIn,
        DcsProvider provider,
        String phone
) {
    public DcsPassenger(String flightNumber, LocalDate flightDate, String surname, String givenName,
                        String pnr, String seat, boolean checkedIn, DcsProvider provider) {
        this(flightNumber, flightDate, surname, givenName, pnr, seat, checkedIn, provider, null);
    }
}
