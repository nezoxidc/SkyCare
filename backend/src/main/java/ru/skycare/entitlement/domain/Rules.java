package ru.skycare.entitlement.domain;

import java.time.LocalDateTime;

/** Пороги ФАП-82 (п. 99). Настраиваются, а не зашиваются в код; version меняется вместе с редакцией правил. */
public record Rules(String version, int hotelDayMinutes, int hotelNightMinutes, int baggageMinutes,
                    int nightStartHour, int nightEndHour) {

    /**
     * Время суток определяем по плановому вылету — с него начинается ожидание.
     * Допущение MVP: в контракте правило не уточнено.
     */
    public DayPart dayPartOf(LocalDateTime scheduledDeparture) {
        int h = scheduledDeparture.getHour();
        boolean night = nightStartHour > nightEndHour
                ? (h >= nightStartHour || h < nightEndHour)
                : (h >= nightStartHour && h < nightEndHour);
        return night ? DayPart.NIGHT : DayPart.DAY;
    }
}
