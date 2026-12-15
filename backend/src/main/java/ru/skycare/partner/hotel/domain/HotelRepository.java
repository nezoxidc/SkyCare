package ru.skycare.partner.hotel.domain;

import java.util.List;

public interface HotelRepository {
    List<Hotel> findAll();

    void save(Hotel hotel);
}
