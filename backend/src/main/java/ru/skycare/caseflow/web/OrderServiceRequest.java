package ru.skycare.caseflow.web;

import jakarta.validation.constraints.NotNull;
import ru.skycare.entitlement.domain.ServiceType;

public record OrderServiceRequest(@NotNull ServiceType serviceType) {}
