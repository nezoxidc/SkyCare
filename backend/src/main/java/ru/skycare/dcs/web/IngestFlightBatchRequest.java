package ru.skycare.dcs.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record IngestFlightBatchRequest(@NotEmpty List<@Valid IngestFlightRequest> flights) {}
