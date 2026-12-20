package ru.skycare.caseflow.web;

import jakarta.validation.constraints.NotBlank;

public record BookingScanRequest(@NotBlank String pnr, @NotBlank String lastName) {}
