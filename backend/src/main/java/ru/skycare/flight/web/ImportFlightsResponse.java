package ru.skycare.flight.web;

public record ImportFlightsResponse(String status, int importedCount, String importedBy) {}
