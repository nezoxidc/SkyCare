package ru.skycare.partner.hotel.application;

import java.util.List;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.application.CaseLookup;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.caseflow.domain.ServiceStatus;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.partner.hotel.domain.HotelRepository;

/** Список броней отеля: услуги типа hotel, выданные именно этому отелю. */
@Service
public class HotelBookingService {
    private final HotelRepository hotels;
    private final ServiceOrderRepository orders;
    private final CaseLookup lookup;

    public HotelBookingService(HotelRepository hotels, ServiceOrderRepository orders, CaseLookup lookup) {
        this.hotels = hotels;
        this.orders = orders;
        this.lookup = lookup;
    }

    public List<Booking> bookings(String hotelId, ServiceStatus status) {
        hotels.findById(hotelId).orElseThrow(() -> new AppException(ErrorCode.HOTEL_NOT_FOUND, "Отель не найден"));
        return orders.findByProvider(ServiceType.HOTEL, hotelId).stream()
                .filter(o -> status == null || o.status() == status)
                .map(this::toBooking)
                .toList();
    }

    private Booking toBooking(ServiceOrder o) {
        Case c = lookup.requireCase(o.caseId());
        return new Booking(o.id(), o.reference(), o.status(), c.surname(), lookup.flightOf(c).flightNumber(),
                o.issuedAt());
    }
}
