package ru.skycare.dcs.domain;

import java.time.LocalDateTime;

/** Сводка по объёму данных в БД (пассажиры, рейсы, регистрации, дубли). */
public record IngestStats(
        String storageMode,
        long passengersCount,
        long flightsCount,
        long checkInsCount,
        long duplicatesRejected,
        LocalDateTime lastReceivedAt
) {}
