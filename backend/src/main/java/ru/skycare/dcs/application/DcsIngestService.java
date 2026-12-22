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
import ru.skycare.common.time.MoscowTime;
import ru.skycare.dcs.domain.DcsClient;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.domain.IngestStats;
import ru.skycare.dcs.domain.StoredCheckIn;
import ru.skycare.dcs.domain.StoredCheckInPage;

/**
 * Приём и валидация входящего потока регистраций пассажиров (посадочных талонов) от поставщиков DCS.
 * Рейсы предварительно загружаются через FlightService поставщиком DCS.
 */
@Service
public class DcsIngestService {
    private final IngestRepository repo;
    private final DcsClient dcsClient;
    private final AtomicLong duplicatesRejected = new AtomicLong(0);

    public DcsIngestService(IngestRepository repo, DcsClient dcsClient) {
        this.repo = repo;
        this.dcsClient = dcsClient;
    }

    @Transactional
    public StoredCheckIn ingestCheckIn(IngestCheckIn checkIn) {
        validateCheckIn(checkIn);

        long flightId = repo.findFlightId(checkIn.flightNumber(), checkIn.flightDate())
                .orElseThrow(() -> new AppException(
                        ErrorCode.FLIGHT_NOT_FOUND,
                        "Рейс " + checkIn.flightNumber() + " на " + checkIn.flightDate()
                                + " не найден в системе. Сначала загрузите расписание рейсов из DCS.",
                        Map.of("flight_number", checkIn.flightNumber(), "flight_date", checkIn.flightDate().toString())));

        Optional<StoredCheckIn> inserted = repo.insertCheckInIfAbsent(flightId, checkIn);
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
                stored.provider(),
                stored.phone()));
        return stored;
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
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return repo.latestCheckIns(safeLimit);
    }

    public StoredCheckInPage searchCheckIns(String q, int offset, int limit) {
        int safeOffset = Math.max(0, offset);
        int safeLimit = Math.max(1, Math.min(limit, 500));
        String trimmed = (q == null || q.isBlank()) ? null : q.trim();
        return repo.searchCheckIns(trimmed, safeOffset, safeLimit);
    }

    public IngestStats stats() {
        return repo.stats(duplicatesRejected.get());
    }

    private static void validateCheckIn(IngestCheckIn c) {
        IngestPassenger p = c.passenger();
        Map<String, Object> errs = new LinkedHashMap<>();
        if (p == null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Отсутствуют данные пассажира");
        }
        LocalDate today = MoscowTime.today();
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
