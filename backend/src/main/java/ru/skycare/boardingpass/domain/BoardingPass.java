package ru.skycare.boardingpass.domain;

import java.time.LocalDate;

/** Данные посадочного талона, разобранные из штрихкода. */
public record BoardingPass(String surname, String givenName, String pnr, String origin, String destination,
                           String carrier, String flightNumber, LocalDate flightDate, String seat,
                           String compartment, String sequenceNumber) {}
