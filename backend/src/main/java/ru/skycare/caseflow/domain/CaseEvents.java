package ru.skycare.caseflow.domain;

public final class CaseEvents {
    private CaseEvents() {}

    public record CaseCreated(String caseId, String flightId, String flightNumber, String surname, String pnr) {}
}
