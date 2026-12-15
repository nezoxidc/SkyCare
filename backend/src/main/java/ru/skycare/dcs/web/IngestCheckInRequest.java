package ru.skycare.dcs.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.LocalDateTime;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;

public record IngestCheckInRequest(
        @NotBlank String eventId,
        @NotBlank String flightNumber,
        @NotNull LocalDate flightDate,
        @Valid IngestFlightRequest flight,
        @NotNull @Valid IngestPassengerRequest passenger,
        @NotBlank String pnr,
        @NotBlank String seat,
        String compartment,
        String sequenceNumber,
        @NotBlank String barcode,
        DcsProvider provider,
        LocalDateTime checkedInAt
) {
    public IngestCheckIn toDomain() {
        return new IngestCheckIn(
                eventId,
                flightNumber,
                flightDate,
                flight == null ? null : flight.toDomain(),
                passenger.toDomain(),
                pnr,
                seat,
                compartment,
                sequenceNumber,
                barcode,
                provider == null ? DcsProvider.S7_DCS : provider,
                checkedInAt);
    }
}
