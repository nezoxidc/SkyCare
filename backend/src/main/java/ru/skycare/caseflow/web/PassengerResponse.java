package ru.skycare.caseflow.web;

import ru.skycare.caseflow.domain.Case;

public record PassengerResponse(String surname, String givenName, String pnr, String seat) {

    static PassengerResponse from(Case c) {
        return new PassengerResponse(c.surname(), c.givenName(), c.pnr(), c.seat());
    }
}
