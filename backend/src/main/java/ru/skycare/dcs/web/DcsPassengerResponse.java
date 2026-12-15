package ru.skycare.dcs.web;

import java.time.LocalDate;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;

public record DcsPassengerResponse(
        String flightNumber,
        LocalDate flightDate,
        String surname,
        String givenName,
        String pnr,
        String seat,
        boolean checkedIn,
        DcsProvider provider
) {
    public static DcsPassengerResponse from(DcsPassenger p) {
        return new DcsPassengerResponse(p.flightNumber(), p.flightDate(), p.surname(), p.givenName(),
                p.pnr(), p.seat(), p.checkedIn(), p.provider());
    }
}
