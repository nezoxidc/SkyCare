package ru.skycare.boardingpass.web;

import jakarta.validation.constraints.NotBlank;

public record ParseRequest(@NotBlank String barcode) {}
