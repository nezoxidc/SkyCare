package ru.skycare.partner.hotel.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;
import ru.skycare.caseflow.domain.ServiceStatus;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.common.web.RequestParams;
import ru.skycare.partner.hotel.application.HotelBookingService;
import ru.skycare.partner.hotel.application.HotelQuotaService;

@RestController
@Tag(name = "Партнёры: отель", description = "Квоты и брони отеля")
public class HotelController {
    private static final String AUTH = "Authorization";

    private final AccessControl access;
    private final HotelQuotaService quotas;
    private final HotelBookingService bookings;

    public HotelController(AccessControl access, HotelQuotaService quotas, HotelBookingService bookings) {
        this.access = access;
        this.quotas = quotas;
        this.bookings = bookings;
    }

    @GetMapping("/api/v1/hotels")
    @Operation(summary = "Список отелей", description = "Роли: airline_staff, hotel.")
    public List<HotelResponse> hotels(@RequestHeader(value = AUTH, required = false) String header) {
        access.require(header, Role.AIRLINE_STAFF, Role.HOTEL);
        return quotas.hotels().stream().map(HotelResponse::from).toList();
    }

    @GetMapping("/api/v1/hotels/{hotelId}/quota")
    @Operation(summary = "Квота отеля на дату", description = "Роли: hotel (только свой отель), airline_staff. Параметр date обязателен. Ошибки: 403, 404 HOTEL_NOT_FOUND.")
    public QuotaResponse quota(@RequestHeader(value = AUTH, required = false) String header,
                               @PathVariable("hotelId") String hotelId,
                               @RequestParam(value = "date", required = false) String date) {
        requireHotelAccess(header, hotelId, Role.AIRLINE_STAFF);
        LocalDate day = RequestParams.requireDate(date, "date");
        return QuotaResponse.from(hotelId, day, quotas.quota(hotelId, day));
    }

    @PutMapping("/api/v1/hotels/{hotelId}/quota")
    @Operation(summary = "Установить квоту отеля на дату", description = "Роль: hotel (только свой отель). Ошибки: 403, 404 HOTEL_NOT_FOUND, 409 QUOTA_BELOW_BOOKED (меньше уже занятого).")
    public QuotaResponse setQuota(@RequestHeader(value = AUTH, required = false) String header,
                                  @PathVariable("hotelId") String hotelId,
                                  @Valid @RequestBody QuotaRequest req) {
        User user = requireHotelAccess(header, hotelId);
        return QuotaResponse.from(hotelId, req.date(), quotas.setQuota(hotelId, req.date(), req.total(), user.login()));
    }

    @GetMapping("/api/v1/hotels/{hotelId}/bookings")
    @Operation(summary = "Брони отеля", description = "Роли: hotel (только свой отель), airline_staff. Фильтр status необязателен.")
    public List<BookingResponse> bookings(@RequestHeader(value = AUTH, required = false) String header,
                                          @PathVariable("hotelId") String hotelId,
                                          @RequestParam(value = "status", required = false) String status) {
        requireHotelAccess(header, hotelId, Role.AIRLINE_STAFF);
        ServiceStatus filter = RequestParams.enumValue(ServiceStatus.class, status, "status");
        return bookings.bookings(hotelId, filter).stream().map(BookingResponse::from).toList();
    }

    /** Отель видит только своё (partner_id == hotel_id); extraRoles — кому ещё разрешено смотреть. */
    private User requireHotelAccess(String header, String hotelId, Role... extraRoles) {
        Role[] roles = new Role[extraRoles.length + 1];
        roles[0] = Role.HOTEL;
        System.arraycopy(extraRoles, 0, roles, 1, extraRoles.length);
        User user = access.require(header, roles);
        if (user.role() == Role.HOTEL && !hotelId.equals(user.partnerId())) {
            throw new AppException(ErrorCode.FORBIDDEN, "Чужой отель");
        }
        return user;
    }
}
