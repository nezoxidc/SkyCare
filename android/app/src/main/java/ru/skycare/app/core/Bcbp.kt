package ru.skycare.app.core

import java.time.LocalDate

/**
 * Разбор штрихкода посадочного талона по стандарту IATA Resolution 792 (BCBP, формат M).
 *
 * Обязательная часть — ровно 60 символов:
 * ```
 * 1       M                  признак формата
 * 2       1                  число сегментов
 * 3-22    SURNAME/NAME       фамилия и имя, 20 символов
 * 23      E                  признак электронного билета
 * 24-30   PNR                код бронирования, 7 символов
 * 31-33   LED                аэропорт вылета
 * 34-36   SVO                аэропорт назначения
 * 37-39   SU                 код перевозчика
 * 40-44   1234               номер рейса
 * 45-47   293                дата вылета, день года
 * 48      Y                  класс обслуживания
 * 49-52   012A               место
 * 53-57   0001               порядковый номер регистрации
 * 58      0                  статус пассажира
 * 59-60   00                 размер условной переменной части, hex
 * ```
 * Парсер работает и на стороне приложения, и на стороне бэкенда: приложение разбирает
 * штрихкод, чтобы сразу показать фамилию и рейс, а бэкенд разбирает его повторно —
 * доверять разбору на клиенте нельзя.
 */
object BcbpParser {

    const val MANDATORY_LENGTH = 60

    sealed interface Result {
        data class Ok(val pass: BoardingPass) : Result
        data class Error(val code: String, val message: String) : Result
    }

    fun parse(raw: String, today: LocalDate = LocalDate.now()): Result {
        val data = raw.trim().replace("\r", "").replace("\n", "")
        if (data.length < MANDATORY_LENGTH) {
            return Result.Error("BCBP_TOO_SHORT", "Штрихкод короче 60 символов — это не посадочный талон")
        }
        if (data[0] != 'M') {
            return Result.Error("BCBP_UNKNOWN_FORMAT", "Поддерживается только формат M стандарта IATA 792")
        }
        val legs = data[1].digitToIntOrNull()
            ?: return Result.Error("BCBP_BAD_LEGS", "Не разобрано число сегментов полёта")

        val name = data.substring(2, 22).trim()
        val surname = name.substringBefore('/').trim()
        val givenName = name.substringAfter('/', "").trim()
        if (surname.isEmpty()) {
            return Result.Error("BCBP_NO_NAME", "В штрихкоде нет фамилии пассажира")
        }

        val pnr = data.substring(23, 30).trim()
        val origin = data.substring(30, 33).trim()
        val destination = data.substring(33, 36).trim()
        val carrier = data.substring(36, 39).trim()
        val flightDigits = data.substring(39, 44).trim().trimStart('0')
        if (carrier.isEmpty() || flightDigits.isEmpty()) {
            return Result.Error("BCBP_NO_FLIGHT", "В штрихкоде нет номера рейса")
        }

        val dayOfYear = data.substring(44, 47).trim().toIntOrNull()
            ?: return Result.Error("BCBP_BAD_DATE", "Не разобрана дата вылета")
        val flightDate = resolveDate(dayOfYear, today)
            ?: return Result.Error("BCBP_BAD_DATE", "День года $dayOfYear вне допустимого диапазона")

        val compartment = data.substring(47, 48).trim()
        val seat = data.substring(48, 52).trim().trimStart('0')
        val sequence = data.substring(52, 57).trim().trimStart('0')

        return Result.Ok(
            BoardingPass(
                raw = data,
                surname = surname,
                givenName = givenName,
                pnr = pnr,
                origin = origin,
                destination = destination,
                carrier = carrier,
                flightNumber = carrier + flightDigits,
                flightDate = flightDate,
                compartment = compartment,
                seat = seat,
                sequenceNumber = sequence,
                legs = legs,
            )
        )
    }

    /**
     * В BCBP записан только день года без года. Подбираем год так, чтобы дата попала
     * в окно от 180 дней назад до 185 дней вперёд относительно текущей даты.
     */
    private fun resolveDate(dayOfYear: Int, today: LocalDate): LocalDate? {
        if (dayOfYear !in 1..366) return null
        for (year in intArrayOf(today.year - 1, today.year, today.year + 1)) {
            val maxDay = if (LocalDate.of(year, 1, 1).isLeapYear) 366 else 365
            if (dayOfYear > maxDay) continue
            val candidate = LocalDate.ofYearDay(year, dayOfYear)
            val days = java.time.temporal.ChronoUnit.DAYS.between(today, candidate)
            if (days in -180..185) return candidate
        }
        return null
    }

    /** Сборка штрихкода. Используется в тестах. */
    fun build(
        surname: String,
        givenName: String,
        pnr: String,
        origin: String,
        destination: String,
        carrier: String,
        flightNumber: Int,
        flightDate: LocalDate,
        seat: String,
        sequence: Int = 1,
        compartment: String = "Y",
    ): String = buildString {
        append('M')
        append('1')
        append("$surname/$givenName".uppercase().padEnd(20).take(20))
        append('E')
        append(pnr.uppercase().padEnd(7).take(7))
        append(origin.uppercase().padEnd(3).take(3))
        append(destination.uppercase().padEnd(3).take(3))
        append(carrier.uppercase().padEnd(3).take(3))
        append(flightNumber.toString().padStart(4, '0').padEnd(5).take(5))
        append(flightDate.dayOfYear.toString().padStart(3, '0'))
        append(compartment.take(1))
        append(seat.uppercase().padStart(4, '0').take(4))
        append(sequence.toString().padStart(4, '0').padEnd(5).take(5))
        append('0')
        append("00")
    }
}

/** Данные пассажира, вынутые из штрихкода. */
data class BoardingPass(
    val raw: String,
    val surname: String,
    val givenName: String,
    val pnr: String,
    val origin: String,
    val destination: String,
    val carrier: String,
    val flightNumber: String,
    val flightDate: LocalDate,
    val compartment: String,
    val seat: String,
    val sequenceNumber: String,
    val legs: Int,
) {
}
