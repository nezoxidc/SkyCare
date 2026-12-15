package ru.skycare.dcs.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import ru.skycare.dcs.domain.IngestPassenger;

public record IngestPassengerRequest(
        String externalId,
        @NotBlank String surname,
        @NotBlank String givenName,
        String patronymic,
        @NotNull LocalDate birthDate,
        @NotBlank String gender,
        @NotBlank String citizenship,
        @NotBlank String documentType,
        @NotBlank String documentNumber,
        String phone,
        String email
) {
    public IngestPassenger toDomain() {
        return new IngestPassenger(externalId, surname, givenName, patronymic, birthDate, gender,
                citizenship, documentType, documentNumber, phone, email);
    }
}
