package ru.skycare.partner.hotel.infra;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import ru.skycare.partner.hotel.domain.Hotel;
import ru.skycare.partner.hotel.domain.HotelRepository;

@Repository
public class InMemoryHotelRepository implements HotelRepository {
    private final Map<String, Hotel> byId = new LinkedHashMap<>();

    @Override
    public synchronized List<Hotel> findAll() {
        return new ArrayList<>(byId.values());
    }

    @Override
    public synchronized Optional<Hotel> findById(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    @Override
    public synchronized void save(Hotel hotel) {
        byId.put(hotel.id(), hotel);
    }
}
