package ru.skycare.partner.hotel.domain;

import java.time.LocalDate;
import java.util.Optional;

/**
 * Квоты номеров. Операции атомарны сами по себе — в PostgreSQL это
 * UPDATE ... SET booked = booked + 1 WHERE booked &lt; total, без блокировок на уровне приложения.
 */
public interface QuotaRepository {
    QuotaSnapshot get(String hotelId, LocalDate date);

    /** Занять один номер; false, если свободных нет. */
    boolean tryReserve(String hotelId, LocalDate date);

    void release(String hotelId, LocalDate date);

    /** Установить общую квоту; пусто, если новое значение меньше уже занятого. */
    Optional<QuotaSnapshot> updateTotal(String hotelId, LocalDate date, int total);
}
