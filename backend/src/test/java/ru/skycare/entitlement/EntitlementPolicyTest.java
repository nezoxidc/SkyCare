package ru.skycare.entitlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import ru.skycare.TestApp;
import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.domain.BaggageEntitlementPolicy;
import ru.skycare.entitlement.domain.DayPart;
import ru.skycare.entitlement.domain.Entitlement;
import ru.skycare.entitlement.domain.HotelEntitlementPolicy;
import ru.skycare.entitlement.domain.Rules;

class EntitlementPolicyTest {
    private final Rules rules = TestApp.RULES;
    private final HotelEntitlementPolicy hotel = new HotelEntitlementPolicy(rules);
    private final BaggageEntitlementPolicy baggage = new BaggageEntitlementPolicy(rules);

    @Test
    void hotelDayThresholdIsStrict() {
        assertFalse(hotel.evaluate(480, DayPart.DAY).entitled());   // ровно порог — ещё не положено
        Entitlement e = hotel.evaluate(481, DayPart.DAY);
        assertTrue(e.entitled());
        assertEquals(ReasonCode.FAP82_P99_HOTEL, e.reasonCode());
    }

    @Test
    void hotelNightThreshold() {
        assertFalse(hotel.evaluate(360, DayPart.NIGHT).entitled());
        assertTrue(hotel.evaluate(361, DayPart.NIGHT).entitled());
    }

    @Test
    void baggageThresholdIgnoresDayPart() {
        assertFalse(baggage.evaluate(120, DayPart.NIGHT).entitled());
        assertTrue(baggage.evaluate(121, DayPart.DAY).entitled());
    }

    @Test
    void explanationsAreHumanReadable() {
        assertEquals("Ожидание 8 ч 40 мин превышает порог 8 ч (дневное время)", hotel.evaluate(520, DayPart.DAY).explanation());
        assertEquals("Ожидание 3 ч 30 мин не превышает порог 8 ч (дневное время)", hotel.evaluate(210, DayPart.DAY).explanation());
        assertEquals("Ожидание 45 мин не превышает порог 2 ч", baggage.evaluate(45, DayPart.DAY).explanation());
        assertEquals(ReasonCode.NOT_ENTITLED, hotel.evaluate(10, DayPart.DAY).reasonCode());
    }

    @Test
    void dayPartBoundaries() {
        assertEquals(DayPart.NIGHT, rules.dayPartOf(LocalDateTime.parse("2026-10-20T22:00:00")));
        assertEquals(DayPart.NIGHT, rules.dayPartOf(LocalDateTime.parse("2026-10-20T05:59:00")));
        assertEquals(DayPart.DAY, rules.dayPartOf(LocalDateTime.parse("2026-10-20T06:00:00")));
        assertEquals(DayPart.DAY, rules.dayPartOf(LocalDateTime.parse("2026-10-20T21:59:00")));
    }
}
