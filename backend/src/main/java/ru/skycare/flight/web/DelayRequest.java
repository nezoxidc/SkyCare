package ru.skycare.flight.web;

import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;
import ru.skycare.flight.domain.DelaySource;

public record DelayRequest(@NotNull LocalDateTime actualDeparture, DelaySource source, String comment) {}
