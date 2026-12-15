package ru.skycare.partner.hotel.web;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;

public record QuotaRequest(@NotNull LocalDate date, @Min(0) int total) {}
