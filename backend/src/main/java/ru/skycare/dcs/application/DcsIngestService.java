package ru.skycare.dcs.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.dcs.domain.DcsClient;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestFlight;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.domain.IngestStats;
import ru.skycare.dcs.domain.StoredCheckIn;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightRepository;

/**
 * Приём и валидация входящего потока данных от поставщиков DCS (например, S7):
 * расписание рейсов и факты регистрации пассажиров (посадочные талоны).
 */
@Service
public class DcsIngestService {
    private final IngestRepository repo;
    private final DcsClient dcsClient;
    private final FlightRepository flights;
    private final AtomicLong duplicatesRejected = new AtomicLong(0);

    public DcsIngestService(IngestRepository repo, DcsClient dcsClient, FlightRepository flights) {
        this.repo = repo;
        this.dcsClient = dcsClient;
        this.flights = flights;
    }

    @Transactional
    public long ingestFlight(IngestFlight flight) {
        validateFlight(flight);
        long id = repo.upsertFlight(flight);
        syncCoreFlight(flight);
        return id;
    }

    @Transactional
    public int ingestFlightsBatch(List<IngestFlight> batch) {
        if (batch == null || batch.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Список рейсов пуст");
        }
        for (IngestFlight f : batch) {
            validateFlight(f);
        }
        int saved = repo.upsertFlightsBatch(batch);
        // Синхронизируем ближайшие рейсы (до 300) в оперативный FlightRepository
        int synced = 0;
        for (IngestFlight f : batch) {
            if (synced >= 300) break;
            syncCoreFlight(f);
            synced++;
        }
        return saved;
    }

    @Transactional
    public StoredCheckIn ingestCheckIn(IngestCheckIn checkIn) {
        validateCheckIn(checkIn);

        // Правило архитектуры: данные о рейсах загружает исключительно сотрудник авиакомпании.
        // DCS не создаёт и не изменяет рейсы — только привязывает посадочный талон к уже существующему рейсу.
        long flightId = resolveExistingFlightId(checkIn.flightNumber(), checkIn.flightDate())
                .orElseThrow(() -> new AppException(
                        ErrorCode.FLIGHT_NOT_FOUND,
                        "Рейс " + checkIn.flightNumber() + " на " + checkIn.flightDate()
                                + " не найден в системе. Данные о рейсах загружает исключительно сотрудник авиакомпании.",
                        Map.of("flight_number", checkIn.flightNumber(), "flight_date", checkIn.flightDate().toString())));

        long passengerId = repo.upsertPassenger(checkIn.passenger());
        Optional<StoredCheckIn> inserted = repo.insertCheckInIfAbsent(flightId, passengerId, checkIn);
        if (inserted.isEmpty()) {
            duplicatesRejected.incrementAndGet();
            throw new AppException(
                    ErrorCode.DUPLICATE_CHECK_IN,
                    "Регистрация уже принята ранее (event_id=" + checkIn.eventId() + ")",
                    Map.of("event_id", checkIn.eventId(), "flight_number", checkIn.flightNumber(), "pnr", checkIn.pnr()));
        }

        StoredCheckIn stored = inserted.get();
        dcsClient.register(new DcsPassenger(
                stored.flightNumber(),
                stored.flightDate(),
                stored.surname(),
                stored.givenName(),
                stored.pnr(),
                stored.seat(),
                true,
                stored.provider()));
        return stored;
    }

    private Optional<Long> resolveExistingFlightId(String flightNumber, LocalDate flightDate) {
        Optional<Long> existing = repo.findFlightId(flightNumber, flightDate);
        if (existing.isPresent()) {
            return existing;
        }
        // В in-memory режиме (без PostgreSQL) рейсы, загруженные сотрудником авиакомпании через FlightService,
        // лежат в FlightRepository — синхронизируем только уже существующий там рейс.
        Optional<Flight> core = flights.findByNumberAndDate(null, flightNumber, flightDate);
        if (core.isEmpty()) {
            return Optional.empty();
        }
        Flight f = core.get();
        return Optional.of(repo.upsertFlight(new IngestFlight(
                f.flightNumber(), f.carrier(), f.flightDate(), f.origin(), f.destination(),
                f.scheduledDeparture(), f.actualDeparture(), null, 180, f.status().value())));
    }

    public BatchSummary ingestCheckInsBatch(List<IngestCheckIn> items) {
        if (items == null || items.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Список регистраций пуст");
        }
        int accepted = 0;
        int duplicates = 0;
        int failed = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            try {
                ingestCheckIn(items.get(i));
                accepted++;
            } catch (AppException e) {
                if (e.code() == ErrorCode.DUPLICATE_CHECK_IN) {
                    duplicates++;
                } else {
                    failed++;
                    if (errors.size() < 20) {
                        errors.add(Map.of("index", i, "code", e.code().name(), "message", e.getMessage()));
                    }
                }
            }
        }
        return new BatchSummary(items.size(), accepted, duplicates, failed, errors);
    }

    public List<StoredCheckIn> latestCheckIns(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return repo.latestCheckIns(safeLimit);
    }

    public IngestStats stats() {
        return repo.stats(duplicatesRejected.get());
    }

    private void syncCoreFlight(IngestFlight f) {
        if (flights.findByNumberAndDate(f.carrier(), f.flightNumber(), f.flightDate()).isPresent()) {
            return;
        }
        String coreId = "DCS-" + f.flightNumber() + "-" + f.flightDate();
        Flight core = new Flight(coreId, f.carrier(), f.flightNumber(), f.flightDate(),
                f.origin(), f.destination(), f.scheduledDeparture());
        if (f.actualDeparture() != null && !f.actualDeparture().isBefore(f.scheduledDeparture())) {
            core.applyDelay(f.actualDeparture(), DelaySource.BOARD);
        }
        flights.save(core);
    }

    private static void validateFlight(IngestFlight f) {
        Map<String, Object> errs = new LinkedHashMap<>();
        if (f.origin() == null || !f.origin().matches("[A-Z]{3}")) errs.put("origin", "ожидается 3-буквенный код IATA");
        if (f.destination() == null || !f.destination().matches("[A-Z]{3}")) errs.put("destination", "ожидается 3-буквенный код IATA");
        if (f.origin() != null && f.origin().equals(f.destination())) errs.put("destination", "маршрут вылета и прилёта совпадает");
        if (f.capacity() <= 0 || f.capacity() > 1000) errs.put("capacity", "вместимость должна быть от 1 до 1000");
        if (!errs.isEmpty()) throw new AppException(ErrorCode.BAD_REQUEST, "Некорректные данные рейса", errs);
    }

    private static void validateCheckIn(IngestCheckIn c) {
        IngestPassenger p = c.passenger();
        Map<String, Object> errs = new LinkedHashMap<>();
        if (p == null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Отсутствуют данные пассажира");
        }
        LocalDate today = LocalDate.now();
        if (p.birthDate() == null || p.birthDate().isAfter(today) || p.birthDate().isBefore(LocalDate.of(1900, 1, 1))) {
            errs.put("passenger.birth_date", "некорректная дата рождения");
        }
        if (p.gender() == null || (!p.gender().equals("M") && !p.gender().equals("F"))) {
            errs.put("passenger.gender", "допустимые значения: M или F");
        }
        if (p.citizenship() == null || !p.citizenship().matches("[A-Z]{2,3}")) {
            errs.put("passenger.citizenship", "ожидается код страны ISO (например, RU, KZ, DE)");
        }
        if (c.barcode() == null || c.barcode().length() < 30 || !c.barcode().startsWith("M")) {
            errs.put("barcode", "ожидается строка посадочного талона формата IATA BCBP (M...)");
        }
        if (!errs.isEmpty()) throw new AppException(ErrorCode.BAD_REQUEST, "Ошибка валидации регистрации", errs);
    }

    public record BatchSummary(int total, int accepted, int duplicates, int failed, List<Map<String, Object>> errors) {}
}
