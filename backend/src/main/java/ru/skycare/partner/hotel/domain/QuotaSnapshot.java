package ru.skycare.partner.hotel.domain;

/** Квота отеля на дату: всего номеров и сколько уже занято. */
public record QuotaSnapshot(int total, int booked) {
    public int available() { return total - booked; }
}
