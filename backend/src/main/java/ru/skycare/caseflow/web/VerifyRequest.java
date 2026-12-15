package ru.skycare.caseflow.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import ru.skycare.entitlement.domain.ServiceType;

public record VerifyRequest(@NotBlank String barcode, @NotNull ServiceType serviceType, String checkpoint) {}
