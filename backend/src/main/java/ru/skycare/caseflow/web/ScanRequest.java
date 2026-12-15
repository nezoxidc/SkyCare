package ru.skycare.caseflow.web;

import jakarta.validation.constraints.NotBlank;

public record ScanRequest(@NotBlank String barcode, String kioskId, String deviceId) {}
