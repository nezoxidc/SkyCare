package ru.skycare.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.skycare.app.core.DayPart
import ru.skycare.app.core.Fap82Evaluator
import ru.skycare.app.core.ServiceType
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class Fap82EvaluatorTest {

    private val day: LocalDate = LocalDate.of(2026, 10, 20)

    private fun at(hour: Int, minute: Int, plusDays: Long = 0) =
        LocalDateTime.of(day.plusDays(plusDays), LocalTime.of(hour, minute))

    @Test
    fun `задержка 8 часов 40 минут днём открывает все три услуги`() {
        val decision = Fap82Evaluator.evaluate(at(14, 30), at(23, 10))
        assertEquals(DayPart.DAY, decision.dayPart)
        assertEquals(520, decision.waitMinutes)
        assertTrue(decision.of(ServiceType.HOTEL)!!.entitled)
        assertTrue(decision.of(ServiceType.TRANSFER)!!.entitled)
        assertTrue(decision.of(ServiceType.BAGGAGE)!!.entitled)
    }

    @Test
    fun `семь часов днём не открывают гостиницу, но открывают хранение багажа`() {
        val decision = Fap82Evaluator.evaluate(at(9, 0), at(16, 0))
        assertFalse(decision.of(ServiceType.HOTEL)!!.entitled)
        assertFalse(decision.of(ServiceType.TRANSFER)!!.entitled)
        assertTrue(decision.of(ServiceType.BAGGAGE)!!.entitled)
    }

    @Test
    fun `шесть часов сорок минут ночью открывают гостиницу по ночному порогу`() {
        val decision = Fap82Evaluator.evaluate(at(23, 40), at(6, 20, plusDays = 1))
        assertEquals(DayPart.NIGHT, decision.dayPart)
        assertEquals(400, decision.waitMinutes)
        assertTrue(decision.of(ServiceType.HOTEL)!!.entitled)
    }

    @Test
    fun `ровно восемь часов днём порог не превышают`() {
        val decision = Fap82Evaluator.evaluate(at(8, 0), at(16, 0))
        assertFalse(decision.of(ServiceType.HOTEL)!!.entitled)
    }

    @Test
    fun `час ожидания не открывает ничего`() {
        val decision = Fap82Evaluator.evaluate(at(12, 0), at(13, 0))
        assertTrue(decision.entitledTypes.isEmpty())
    }

    @Test
    fun `рейс без задержки прав не даёт`() {
        val decision = Fap82Evaluator.evaluate(at(18, 0), at(18, 0))
        assertEquals(0, decision.waitMinutes)
        assertTrue(decision.entitledTypes.isEmpty())
    }

    @Test
    fun `трансфер следует за гостиницей`() {
        val granted = Fap82Evaluator.evaluate(at(14, 30), at(23, 10))
        val refused = Fap82Evaluator.evaluate(at(9, 0), at(16, 0))
        assertEquals(
            granted.of(ServiceType.HOTEL)!!.entitled,
            granted.of(ServiceType.TRANSFER)!!.entitled,
        )
        assertEquals(
            refused.of(ServiceType.HOTEL)!!.entitled,
            refused.of(ServiceType.TRANSFER)!!.entitled,
        )
    }

    @Test
    fun `минуты переводятся в человеческий формат`() {
        assertEquals("8 ч 40 мин", Fap82Evaluator.formatMinutes(520))
        assertEquals("6 ч", Fap82Evaluator.formatMinutes(360))
        assertEquals("45 мин", Fap82Evaluator.formatMinutes(45))
    }
}
