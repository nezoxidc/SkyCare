package ru.skycare.dcs.web;

import java.time.LocalDateTime;
import ru.skycare.dcs.domain.IngestStats;

public record IngestStatsResponse(
        String storageMode,
        long passengersCount,
        long flightsCount,
        long checkInsCount,
        long duplicatesRejected,
        LocalDateTime lastReceivedAt
) {
    public static IngestStatsResponse from(IngestStats s) {
        return new IngestStatsResponse(s.storageMode(), s.passengersCount(), s.flightsCount(),
                s.checkInsCount(), s.duplicatesRejected(), s.lastReceivedAt());
    }
}
