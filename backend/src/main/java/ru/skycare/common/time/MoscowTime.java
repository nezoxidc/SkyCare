package ru.skycare.common.time;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * Единый часовой пояс платформы SkyCare — московское время (Europe/Moscow, UTC+3).
 * Все LocalDateTime в домене и REST API трактуются как МСК и конвертируются в/из TIMESTAMPTZ через Europe/Moscow.
 */
public final class MoscowTime {
    public static final String ZONE_ID_NAME = "Europe/Moscow";
    public static final ZoneId ZONE = ZoneId.of(ZONE_ID_NAME);

    private MoscowTime() {}

    public static Clock systemClock() {
        return Clock.system(ZONE);
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }

    public static LocalDateTime now(Clock clock) {
        return clock == null ? now() : LocalDateTime.now(clock);
    }

    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    public static OffsetDateTime toOffsetDateTime(LocalDateTime mskLocal) {
        return mskLocal.atZone(ZONE).toOffsetDateTime();
    }

    public static Instant toInstant(LocalDateTime mskLocal) {
        return mskLocal.atZone(ZONE).toInstant();
    }

    public static Timestamp toTimestamp(LocalDateTime mskLocal) {
        return Timestamp.from(toInstant(mskLocal));
    }

    public static LocalDateTime fromInstant(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZONE);
    }
}
