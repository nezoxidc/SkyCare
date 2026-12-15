package ru.skycare.flight.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.LocalDateTime;
import ru.skycare.flight.application.FlightService;

public record CreateFlightRequest(
        String carrier,
        @NotBlank String flightNumber,
        LocalDate flightDate,
        @NotBlank String origin,
        @NotBlank String destination,
        @NotNull LocalDateTime scheduledDeparture,
        LocalDateTime actualDeparture
) {
    public FlightService.FlightUploadItem toItem() {
        return new FlightService.FlightUploadItem(
                carrier, flightNumber, flightDate, origin, destination, scheduledDeparture, actualDeparture);
    }
}
