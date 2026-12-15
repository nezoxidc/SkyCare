package ru.skycare.partner.hotel.domain;

import java.util.List;
import java.util.Optional;

public interface HotelRepository {
    List<Hotel> findAll();

    Optional<Hotel> findById(String id);

    void save(Hotel hotel);
}
