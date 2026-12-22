package ru.skycare.flight.application;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.common.event.DomainEventPublisher;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightCalendarDay;
import ru.skycare.flight.domain.FlightEvents;
import ru.skycare.flight.domain.FlightFilter;
import ru.skycare.flight.domain.FlightPage;
import ru.skycare.flight.domain.FlightRepository;
import ru.skycare.flight.domain.FlightSearchQuery;

@Service
public class FlightService {
    private final FlightRepository flights;
    private final DomainEventPublisher events;

    public FlightService(FlightRepository flights, DomainEventPublisher events) {
        this.flights = flights;
        this.events = events;
    }

    public List<Flight> list(FlightFilter filter) {
        return flights.findAll().stream().filter(filter::matches).toList();
    }

    public List<FlightCalendarDay> calendar(int days) {
        int clamped = Math.max(1, Math.min(days, 120));
        return flights.calendar(clamped);
    }

    public FlightPage search(FlightSearchQuery query) {
        if (query.fromDate() != null && query.toDate() != null && query.fromDate().isAfter(query.toDate())) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Параметр from_date не может быть позже to_date");
        }
        return flights.search(query);
    }

    public Flight get(String flightId) {
        return flights.findById(flightId)
                .orElseThrow(() -> new AppException(ErrorCode.FLIGHT_NOT_FOUND, "Рейс не найден"));
    }

    /** Загрузка одного рейса поставщиком DCS. */
    @Transactional
    public Flight uploadFlight(String carrier, String flightNumber, LocalDate flightDate,
                               String origin, String destination, LocalDateTime scheduledDeparture,
                               LocalDateTime actualDeparture, String actor) {
        Flight candidate = buildAndValidate(carrier, flightNumber, flightDate, origin, destination,
                scheduledDeparture, actualDeparture);
        Flight saved = flights.upsert(candidate);
        events.publish(new FlightEvents.FlightUploaded(
                saved.id(), saved.flightNumber(), saved.origin() + "->" + saved.destination(), actor));
        return saved;
    }

    /** Массовая загрузка расписания рейсов поставщиком DCS. */
    @Transactional
    public int importFlights(List<FlightUploadItem> items, String actor) {
        if (items == null || items.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Список рейсов для загрузки пуст");
        }
        List<Flight> validated = new ArrayList<>(items.size());
        for (FlightUploadItem item : items) {
            validated.add(buildAndValidate(item.carrier(), item.flightNumber(), item.flightDate(),
                    item.origin(), item.destination(), item.scheduledDeparture(), item.actualDeparture()));
        }
        int saved = flights.upsertBatch(validated);
        events.publish(new FlightEvents.FlightsImported(saved, actor));
        return saved;
    }

    /** Ручной ввод фактического вылета сотрудником авиакомпании. Пересчёт прав — дело подписчиков события. */
    @Transactional
    public Flight updateDelay(String flightId, LocalDateTime actualDeparture, DelaySource source, String comment,
                              String actor) {
        if (actualDeparture == null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Нужно поле actual_departure");
        }
        Flight flight = get(flightId);
        flight.applyDelay(actualDeparture, source == null ? DelaySource.MANUAL : source, comment);
        flights.save(flight);
        events.publish(new FlightEvents.FlightDelayUpdated(flight.id(), flight.flightNumber(),
                flight.delayMinutes(), flight.delaySource(), comment, actor));
        return flight;
    }

    private static Flight buildAndValidate(String rawCarrier, String rawNumber, LocalDate rawDate,
                                           String rawOrigin, String rawDest,
                                           LocalDateTime scheduledDeparture, LocalDateTime actualDeparture) {
        Map<String, Object> errs = new LinkedHashMap<>();
        String number = norm(rawNumber);
        String carrier = norm(rawCarrier);
        if (carrier.isEmpty() && number.length() >= 2) {
            carrier = number.substring(0, 2);
        }
        String origin = norm(rawOrigin);
        String dest = norm(rawDest);

        if (number.isEmpty() || !number.matches("[A-Z0-9]{2}\\d{1,5}[A-Z]?")) {
            errs.put("flight_number", "ожидается номер рейса вида S71042 или SU1234");
        }
        if (carrier.isEmpty() || !carrier.matches("[A-Z0-9]{2,3}")) {
            errs.put("carrier", "ожидается код авиакомпании IATA (например, S7, SU)");
        }
        if (!origin.matches("[A-Z]{3}")) {
            errs.put("origin", "ожидается 3-буквенный код аэропорта вылета IATA");
        }
        if (!dest.matches("[A-Z]{3}")) {
            errs.put("destination", "ожидается 3-буквенный код аэропорта прилёта IATA");
        }
        if (!origin.isEmpty() && origin.equals(dest)) {
            errs.put("destination", "аэропорты вылета и прилёта не могут совпадать");
        }
        if (scheduledDeparture == null) {
            errs.put("scheduled_departure", "нужно плановое время вылета (ISO-8601)");
        }
        if (scheduledDeparture != null && actualDeparture != null && actualDeparture.isBefore(scheduledDeparture)) {
            errs.put("actual_departure", "фактический вылет не может быть раньше планового");
        }
        if (!errs.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Некорректные данные рейса", errs);
        }

        LocalDate flightDate = rawDate != null ? rawDate : scheduledDeparture.toLocalDate();
        Flight flight = new Flight("", carrier, number, flightDate, origin, dest, scheduledDeparture);
        if (actualDeparture != null) {
            flight.applyDelay(actualDeparture, DelaySource.MANUAL);
        }
        return flight;
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }

    public record FlightUploadItem(String carrier, String flightNumber, LocalDate flightDate,
                                   String origin, String destination, LocalDateTime scheduledDeparture,
                                   LocalDateTime actualDeparture) {}
}
