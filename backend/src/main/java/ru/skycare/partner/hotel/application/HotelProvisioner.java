package ru.skycare.partner.hotel.application;

import java.time.LocalDate;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.application.ServiceProvisioner;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;
import ru.skycare.partner.hotel.domain.Hotel;
import ru.skycare.partner.hotel.domain.HotelRepository;
import ru.skycare.partner.hotel.domain.QuotaRepository;

/** Выделяет номер из квоты первого отеля со свободными номерами на дату рейса. Нет номеров → ручной режим. */
@Service
public class HotelProvisioner implements ServiceProvisioner {
    private final HotelRepository hotels;
    private final QuotaRepository quotas;

    public HotelProvisioner(HotelRepository hotels, QuotaRepository quotas) {
        this.hotels = hotels;
        this.quotas = quotas;
    }

    @Override
    public ServiceType type() { return ServiceType.HOTEL; }

    @Override
    public Allocation allocate(Flight flight, int orderNumber) {
        for (Hotel hotel : hotels.findAll()) {
            if (quotas.tryReserve(hotel.id(), flight.flightDate())) {
                return Allocation.issued(hotel.id(), hotel.name(), hotel.address(),
                        String.format("BRN-%04d", orderNumber), hotel.id() + "|" + flight.flightDate(),
                        "Заезд по посадочному талону, повторная проверка не нужна");
            }
        }
        return Allocation.manualRequired(ReasonCode.NO_QUOTA, "Свободных номеров нет — нужен сотрудник авиакомпании");
    }

    @Override
    public void release(ServiceOrder order) {
        String[] parts = order.resourceRef().split("\\|", 2);
        quotas.release(parts[0], LocalDate.parse(parts[1]));
    }
}
