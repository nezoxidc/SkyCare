package ru.skycare.app.core

import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime

/** Услуги, которые закрывает SkyCare. */
enum class ServiceType(val code: String, val title: String) {
    HOTEL("hotel", "Отель"),
    TRANSFER("transfer", "Трансфер"),
    BAGGAGE("baggage", "Хранение багажа");

    companion object {
        fun fromCode(code: String): ServiceType? = entries.firstOrNull { it.code == code }
    }
}

/** Пороги п. 99 ФАП-82. Версия правил попадает в журнал: видно, по какой редакции выдана услуга. */
data class Fap82Rules(
    val version: String = "fap82-p99-v1",
    val hotelDayMinutes: Int = 8 * 60,
    val hotelNightMinutes: Int = 6 * 60,
    val baggageMinutes: Int = 2 * 60,
    val nightStartHour: Int = 22,
    val nightEndHour: Int = 6,
    /** Доля ожидания, приходящаяся на ночь, при которой берём ночной порог. */
    val nightShareThreshold: Double = 0.5,
) {
    companion object {
        val DEFAULT = Fap82Rules()
    }
}

/** Дневное или ночное ожидание — от этого зависит порог размещения. */
enum class DayPart(val code: String, val title: String) {
    DAY("day", "дневное время"),
    NIGHT("night", "ночное время")
}

/** Решение по одной услуге: положена или нет и на каком основании. */
data class Entitlement(
    val serviceType: ServiceType,
    val entitled: Boolean,
    val waitMinutes: Int,
    val thresholdMinutes: Int,
    val dayPart: DayPart,
    val reasonCode: String,
    val explanation: String,
)

/** Итог проверки прав пассажира по рейсу. */
data class EntitlementDecision(
    val waitMinutes: Int,
    val dayPart: DayPart,
    val rulesVersion: String,
    val entitlements: List<Entitlement>,
) {
    fun of(type: ServiceType): Entitlement? = entitlements.firstOrNull { it.serviceType == type }
    val entitledTypes: List<ServiceType> get() = entitlements.filter { it.entitled }.map { it.serviceType }
}

/**
 * Проверка прав по ФАП-82 п. 99.
 *
 * Правила:
 * - гостиница — ожидание более 8 ч днём и более 6 ч ночью;
 * - трансфер — только вместе с гостиницей: он положен, когда гостиница предоставляется;
 * - хранение багажа — ожидание более 2 ч.
 *
 * Дневное или ночное ожидание определяем по тому, какая часть интервала ожидания
 * попадает в ночное окно 22:00–06:00. Если ночью проходит половина ожидания и больше,
 * применяем ночной порог: он мягче, и спор трактуем в пользу пассажира.
 */
object Fap82Evaluator {

    fun evaluate(
        scheduledDeparture: LocalDateTime,
        actualDeparture: LocalDateTime,
        rules: Fap82Rules = Fap82Rules.DEFAULT,
    ): EntitlementDecision {
        val waitMinutes = Duration.between(scheduledDeparture, actualDeparture).toMinutes()
            .coerceAtLeast(0).toInt()
        val dayPart = dayPartOf(scheduledDeparture, actualDeparture, rules)

        val hotelThreshold = if (dayPart == DayPart.NIGHT) rules.hotelNightMinutes else rules.hotelDayMinutes
        val hotel = Entitlement(
            serviceType = ServiceType.HOTEL,
            entitled = waitMinutes > hotelThreshold,
            waitMinutes = waitMinutes,
            thresholdMinutes = hotelThreshold,
            dayPart = dayPart,
            reasonCode = if (waitMinutes > hotelThreshold) "FAP82_P99_HOTEL" else "BELOW_HOTEL_THRESHOLD",
            explanation = if (waitMinutes > hotelThreshold) {
                "Ожидание ${formatMinutes(waitMinutes)} превышает порог ${formatMinutes(hotelThreshold)} (${dayPart.title})"
            } else {
                "Ожидание ${formatMinutes(waitMinutes)} не превышает порог ${formatMinutes(hotelThreshold)} (${dayPart.title})"
            },
        )

        val transfer = Entitlement(
            serviceType = ServiceType.TRANSFER,
            entitled = hotel.entitled,
            waitMinutes = waitMinutes,
            thresholdMinutes = hotelThreshold,
            dayPart = dayPart,
            reasonCode = if (hotel.entitled) "FAP82_P99_TRANSFER" else "HOTEL_NOT_GRANTED",
            explanation = if (hotel.entitled) {
                "Доставка аэропорт — гостиница положена вместе с размещением"
            } else {
                "Трансфер положен только вместе с размещением в гостинице"
            },
        )

        val baggage = Entitlement(
            serviceType = ServiceType.BAGGAGE,
            entitled = waitMinutes > rules.baggageMinutes,
            waitMinutes = waitMinutes,
            thresholdMinutes = rules.baggageMinutes,
            dayPart = dayPart,
            reasonCode = if (waitMinutes > rules.baggageMinutes) "FAP82_P99_BAGGAGE" else "BELOW_BAGGAGE_THRESHOLD",
            explanation = if (waitMinutes > rules.baggageMinutes) {
                "Ожидание ${formatMinutes(waitMinutes)} превышает порог ${formatMinutes(rules.baggageMinutes)}"
            } else {
                "Ожидание ${formatMinutes(waitMinutes)} не превышает порог ${formatMinutes(rules.baggageMinutes)}"
            },
        )

        return EntitlementDecision(
            waitMinutes = waitMinutes,
            dayPart = dayPart,
            rulesVersion = rules.version,
            entitlements = listOf(hotel, transfer, baggage),
        )
    }

    /** Доля ожидания, попавшая в ночное окно, с точностью до минуты. */
    fun nightShare(from: LocalDateTime, to: LocalDateTime, rules: Fap82Rules = Fap82Rules.DEFAULT): Double {
        val total = Duration.between(from, to).toMinutes()
        if (total <= 0) return 0.0
        var night = 0L
        var cursor = from
        while (cursor.isBefore(to)) {
            if (isNight(cursor.toLocalTime(), rules)) night++
            cursor = cursor.plusMinutes(1)
        }
        return night.toDouble() / total.toDouble()
    }

    private fun dayPartOf(from: LocalDateTime, to: LocalDateTime, rules: Fap82Rules): DayPart {
        if (!to.isAfter(from)) {
            return if (isNight(from.toLocalTime(), rules)) DayPart.NIGHT else DayPart.DAY
        }
        return if (nightShare(from, to, rules) >= rules.nightShareThreshold) DayPart.NIGHT else DayPart.DAY
    }

    private fun isNight(time: LocalTime, rules: Fap82Rules): Boolean {
        val hour = time.hour
        return if (rules.nightStartHour > rules.nightEndHour) {
            hour >= rules.nightStartHour || hour < rules.nightEndHour
        } else {
            hour in rules.nightStartHour until rules.nightEndHour
        }
    }

    fun formatMinutes(minutes: Int): String {
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours == 0 -> "$rest мин"
            rest == 0 -> "$hours ч"
            else -> "$hours ч $rest мин"
        }
    }
}
