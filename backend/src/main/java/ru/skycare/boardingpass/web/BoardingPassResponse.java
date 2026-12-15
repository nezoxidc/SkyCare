package ru.skycare.boardingpass.web;

import java.time.LocalDate;
import ru.skycare.boardingpass.domain.BoardingPass;

public record BoardingPassResponse(String surname, String givenName, String pnr, String origin, String destination,
                                   String carrier, String flightNumber, LocalDate flightDate, String seat,
                                   String compartment, String sequenceNumber, String phone) {

    static BoardingPassResponse from(BoardingPass p) {
        return new BoardingPassResponse(p.surname(), p.givenName(), p.pnr(), p.origin(), p.destination(),
                p.carrier(), p.flightNumber(), p.flightDate(), p.seat(), p.compartment(), p.sequenceNumber(), p.phone());
    }
}
