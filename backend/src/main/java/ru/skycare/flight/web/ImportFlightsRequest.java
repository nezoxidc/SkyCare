package ru.skycare.flight.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record ImportFlightsRequest(@NotEmpty List<@Valid CreateFlightRequest> flights) {}
