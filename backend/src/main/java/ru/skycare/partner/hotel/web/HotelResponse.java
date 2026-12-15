package ru.skycare.partner.hotel.web;

import ru.skycare.partner.hotel.domain.Hotel;

public record HotelResponse(String id, String name, String address, double distanceKm, String phone) {

    static HotelResponse from(Hotel h) {
        return new HotelResponse(h.id(), h.name(), h.address(), h.distanceKm(), h.phone());
    }
}
