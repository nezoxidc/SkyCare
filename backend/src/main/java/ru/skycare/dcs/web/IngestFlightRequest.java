package ru.skycare.dcs.web;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.LocalDateTime;
import ru.skycare.dcs.domain.IngestFlight;

public record IngestFlightRequest(
        @NotBlank String flightNumber,
        @NotBlank String carrier,
        @NotNull LocalDate flightDate,
        @NotBlank String origin,
        @NotBlank String destination,
        @NotNull LocalDateTime scheduledDeparture,
        LocalDateTime actualDeparture,
        String aircraftType,
        @Min(1) Integer capacity,
        String status
) {
    public IngestFlight toDomain() {
        return new IngestFlight(
                flightNumber,
                carrier,
                flightDate,
                origin,
                destination,
                scheduledDeparture,
                actualDeparture,
                aircraftType,
                capacity == null ? 200 : capacity,
                status == null ? "scheduled" : status);
    }
}
