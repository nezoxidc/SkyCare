package ru.skycare.partner.hotel.application;

import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.common.event.DomainEventPublisher;
import ru.skycare.partner.hotel.domain.Hotel;
import ru.skycare.partner.hotel.domain.HotelEvents;
import ru.skycare.partner.hotel.domain.HotelRepository;
import ru.skycare.partner.hotel.domain.QuotaRepository;
import ru.skycare.partner.hotel.domain.QuotaSnapshot;

@Service
public class HotelQuotaService {
    private final HotelRepository hotels;
    private final QuotaRepository quotas;
    private final DomainEventPublisher events;

    public HotelQuotaService(HotelRepository hotels, QuotaRepository quotas, DomainEventPublisher events) {
        this.hotels = hotels;
        this.quotas = quotas;
        this.events = events;
    }

    public List<Hotel> hotels() {
        return hotels.findAll();
    }

    public QuotaSnapshot quota(String hotelId, LocalDate date) {
        requireHotel(hotelId);
        return quotas.get(hotelId, date);
    }

    public QuotaSnapshot setQuota(String hotelId, LocalDate date, int total, String actor) {
        requireHotel(hotelId);
        if (total < 0) throw new AppException(ErrorCode.BAD_REQUEST, "total должно быть >= 0");
        QuotaSnapshot current = quotas.get(hotelId, date);
        QuotaSnapshot updated = quotas.updateTotal(hotelId, date, total).orElseThrow(() -> new AppException(
                ErrorCode.QUOTA_BELOW_BOOKED,
                "Квота " + total + " меньше уже забронированного (" + current.booked() + ")"));
        events.publish(new HotelEvents.QuotaUpdated(hotelId, date, total, actor));
        return updated;
    }

    private void requireHotel(String hotelId) {
        hotels.findById(hotelId).orElseThrow(() -> new AppException(ErrorCode.HOTEL_NOT_FOUND, "Отель не найден"));
    }
}
