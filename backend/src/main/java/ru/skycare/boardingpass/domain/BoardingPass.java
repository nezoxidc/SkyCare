package ru.skycare.boardingpass.domain;

import java.time.LocalDate;

/** Данные посадочного талона, разобранные из штрихкода (включая номер телефона пассажира). */
public record BoardingPass(String surname, String givenName, String pnr, String origin, String destination,
                           String carrier, String flightNumber, LocalDate flightDate, String seat,
                           String compartment, String sequenceNumber, String phone) {

    public BoardingPass(String surname, String givenName, String pnr, String origin, String destination,
                        String carrier, String flightNumber, LocalDate flightDate, String seat,
                        String compartment, String sequenceNumber) {
        this(surname, givenName, pnr, origin, destination, carrier, flightNumber, flightDate, seat,
                compartment, sequenceNumber, null);
    }

    public BoardingPass withPhone(String newPhone) {
        return new BoardingPass(surname, givenName, pnr, origin, destination, carrier, flightNumber,
                flightDate, seat, compartment, sequenceNumber, newPhone);
    }
}
