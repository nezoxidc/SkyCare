package ru.skycare.dcs.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.LocalDateTime;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestPassenger;

public record IngestCheckInRequest(
        @NotBlank String eventId,
        @NotBlank String flightNumber,
        @NotNull LocalDate flightDate,
        @NotNull @Valid IngestPassengerRequest passenger,
        @NotBlank String pnr,
        @NotBlank String seat,
        String compartment,
        String sequenceNumber,
        @NotBlank String barcode,
        DcsProvider provider,
        LocalDateTime checkedInAt,
        String phone
) {
    public IngestCheckIn toDomain() {
        IngestPassenger pax = passenger.toDomain();
        if ((pax.phone() == null || pax.phone().isBlank()) && phone != null && !phone.isBlank()) {
            pax = new IngestPassenger(
                    pax.externalId(), pax.surname(), pax.givenName(), pax.patronymic(),
                    pax.birthDate(), pax.gender(), pax.citizenship(), pax.documentType(),
                    pax.documentNumber(), phone.trim(), pax.email());
        }
        return new IngestCheckIn(
                eventId,
                flightNumber,
                flightDate,
                pax,
                pnr,
                seat,
                compartment,
                sequenceNumber,
                barcode,
                provider == null ? DcsProvider.S7_DCS : provider,
                checkedInAt);
    }
}
