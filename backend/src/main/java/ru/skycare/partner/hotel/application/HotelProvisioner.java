package ru.skycare.partner.hotel.application;

import java.time.LocalDate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.application.ServiceProvisioner;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;
import ru.skycare.partner.client.application.PartnerCallResult;
import ru.skycare.partner.client.application.PartnerEmulatorClient;
import ru.skycare.partner.client.application.PartnerEmulatorClient.HotelBookingRequest;
import ru.skycare.partner.client.application.PartnerEmulatorClient.HotelBookingResponse;
import ru.skycare.partner.hotel.domain.Hotel;
import ru.skycare.partner.hotel.domain.HotelRepository;
import ru.skycare.partner.hotel.domain.QuotaRepository;

/**
 * Выделяет номер в отеле-партнёре: при активном внешнем API партнёра бронирует номер по HTTP,
 * а в автономном режиме использует локальную квоту отелей. Нет номеров или сбой API → ручной режим.
 */
@Service
public class HotelProvisioner implements ServiceProvisioner {
    private static final String REMOTE_PREFIX = "REMOTE:";

    private final HotelRepository hotels;
    private final QuotaRepository quotas;
    private final PartnerEmulatorClient partnerClient;

    public HotelProvisioner(HotelRepository hotels, QuotaRepository quotas) {
        this(hotels, quotas, PartnerEmulatorClient.disabled());
    }

    @Autowired
    public HotelProvisioner(HotelRepository hotels, QuotaRepository quotas, PartnerEmulatorClient partnerClient) {
        this.hotels = hotels;
        this.quotas = quotas;
        this.partnerClient = partnerClient == null ? PartnerEmulatorClient.disabled() : partnerClient;
    }

    @Override
    public ServiceType type() { return ServiceType.HOTEL; }

    @Override
    public Allocation allocate(Flight flight, int orderNumber) {
        return allocate(null, flight, orderNumber);
    }

    @Override
    public Allocation allocate(Case caze, Flight flight, int orderNumber) {
        if (partnerClient.isEnabled()) {
            return allocateRemote(caze, flight, orderNumber);
        }
        return allocateLocal(flight, orderNumber);
    }

    private Allocation allocateRemote(Case caze, Flight flight, int orderNumber) {
        LocalDate checkIn = flight.flightDate();
        LocalDate checkOut = checkIn.plusDays(1);
        HotelBookingRequest req = new HotelBookingRequest(
                flight.origin(),
                passengerName(caze),
                flight.flightNumber(),
                caze == null ? "" : nonBlank(caze.pnr(), ""),
                checkIn.toString(),
                checkOut.toString());

        PartnerCallResult<HotelBookingResponse> res = partnerClient.bookHotel(req);
        if (res.isOk()) {
            HotelBookingResponse b = res.data();
            String providerId = nonBlank(b.hotelId(), "HT-EXT");
            String providerName = nonBlank(b.hotelName(), "Отель-партнёр");
            String address = formatAddress(b.address(), b.city());
            String reference = nonBlank(b.bookingId(), String.format("BRN-%04d", orderNumber));
            return Allocation.issued(
                    providerId,
                    providerName,
                    address,
                    reference,
                    REMOTE_PREFIX + reference,
                    "Заезд по посадочному талону, бронь подтверждена партнёрским отелем");
        }
        if (res.isNoCapacity()) {
            return Allocation.manualRequired(ReasonCode.NO_QUOTA,
                    "Свободных номеров у партнёрских отелей нет — нужен сотрудник авиакомпании");
        }
        return Allocation.manualRequired(ReasonCode.PARTNER_UNAVAILABLE,
                "API бронирования отелей временно недоступен — нужен сотрудник авиакомпании");
    }

    private Allocation allocateLocal(Flight flight, int orderNumber) {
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
        String ref = order.resourceRef();
        if (ref == null || ref.isBlank()) {
            return;
        }
        if (ref.startsWith(REMOTE_PREFIX)) {
            if (partnerClient.isEnabled()) {
                partnerClient.cancelHotelBooking(ref.substring(REMOTE_PREFIX.length()));
            }
            return;
        }
        String[] parts = ref.split("\\|", 2);
        if (parts.length == 2) {
            quotas.release(parts[0], LocalDate.parse(parts[1]));
        }
    }

    private static String passengerName(Case caze) {
        if (caze == null) return "PASSENGER";
        String full = ((caze.surname() == null ? "" : caze.surname()) + " "
                + (caze.givenName() == null ? "" : caze.givenName())).trim();
        return full.isEmpty() ? "PASSENGER" : full;
    }

    private static String formatAddress(String address, String city) {
        String a = address == null ? "" : address.trim();
        String c = city == null ? "" : city.trim();
        if (a.isEmpty()) return c.isEmpty() ? null : c;
        if (c.isEmpty() || a.toLowerCase().contains(c.toLowerCase())) return a;
        return c + ", " + a;
    }

    private static String nonBlank(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }
}
