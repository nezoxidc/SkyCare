package ru.skycare.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.skycare.app.core.BcbpParser
import java.time.LocalDate

class BcbpParserTest {

    private val today: LocalDate = LocalDate.of(2026, 10, 20)

    private fun barcode() = BcbpParser.build(
        surname = "IVANOV",
        givenName = "IVAN",
        pnr = "ABC1234",
        origin = "LED",
        destination = "SVO",
        carrier = "SU",
        flightNumber = 1234,
        flightDate = today,
        seat = "12A",
        sequence = 1,
    )

    @Test
    fun `обязательная часть штрихкода занимает 60 символов`() {
        assertEquals(60, barcode().length)
    }

    @Test
    fun `штрихкод разбирается в данные пассажира`() {
        val result = BcbpParser.parse(barcode(), today)
        assertTrue(result is BcbpParser.Result.Ok)
        val pass = (result as BcbpParser.Result.Ok).pass
        assertEquals("IVANOV", pass.surname)
        assertEquals("IVAN", pass.givenName)
        assertEquals("ABC1234", pass.pnr)
        assertEquals("SU1234", pass.flightNumber)
        assertEquals("LED", pass.origin)
        assertEquals("SVO", pass.destination)
        assertEquals("12A", pass.seat)
        assertEquals(today, pass.flightDate)
    }

    @Test
    fun `буквенно-цифровой код перевозчика разбирается верно`() {
        val result = BcbpParser.parse(
            BcbpParser.build("SIDOROV", "PETR", "GHI9012", "SVO", "AER", "N4", 523, today, "7B", 3),
            today,
        )
        assertTrue(result is BcbpParser.Result.Ok)
        assertEquals("N4523", (result as BcbpParser.Result.Ok).pass.flightNumber)
    }

    @Test
    fun `короткая строка отклоняется`() {
        val result = BcbpParser.parse("M1IVANOV", today)
        assertTrue(result is BcbpParser.Result.Error)
        assertEquals("BCBP_TOO_SHORT", (result as BcbpParser.Result.Error).code)
    }

    @Test
    fun `чужой формат отклоняется`() {
        val result = BcbpParser.parse("X".repeat(60), today)
        assertTrue(result is BcbpParser.Result.Error)
        assertEquals("BCBP_UNKNOWN_FORMAT", (result as BcbpParser.Result.Error).code)
    }

    @Test
    fun `день года без года разворачивается в ближайшую дату`() {
        val newYear = LocalDate.of(2027, 1, 3)
        val code = BcbpParser.build("PETROV", "PETR", "AAA1111", "SVO", "LED", "SU", 1, newYear, "1A")
        val result = BcbpParser.parse(code, LocalDate.of(2026, 12, 28))
        assertTrue(result is BcbpParser.Result.Ok)
        assertEquals(newYear, (result as BcbpParser.Result.Ok).pass.flightDate)
    }
}
