package ru.skycare.entitlement.domain;

import ru.skycare.common.ReasonCode;

/** Результат проверки права на один вид услуги, с человекочитаемым объяснением. */
public record Entitlement(ServiceType serviceType, boolean entitled, int waitMinutes, int thresholdMinutes,
                          DayPart dayPart, ReasonCode reasonCode, String explanation) {}
