package ru.skycare.dcs.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.dcs.domain.DcsClient;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.IngestRepository;
import ru.skycare.dcs.domain.StoredCheckIn;

/** Проверка подлинности посадочного талона через DCS (БД принятых регистраций + адаптер DCS) и просмотр манифеста. */
@Service
public class DcsService {
    private static final Pattern PNR_PATTERN = Pattern.compile("^[A-Z0-9]{4,10}$");

    private final DcsClient client;
    private final IngestRepository ingest;

    public DcsService(DcsClient client, IngestRepository ingest) {
        this.client = client;
        this.ingest = ingest;
    }

    /**
     * Подтверждает в DCS, что пассажир действительно зарегистрирован на указанный рейс.
     * Сначала проверяет реальную БД принятых регистраций (PostgreSQL), затем локальный адаптер DCS.
     */
    public DcsPassenger verifyCheckedIn(String flightNumber, LocalDate flightDate, String surname, String pnr) {
        Optional<DcsPassenger> fromDb = ingest.findCheckedInPassenger(flightNumber, flightDate, surname, pnr);
        Optional<DcsPassenger> found = fromDb.isPresent()
                ? fromDb
                : client.findPassenger(flightNumber, flightDate, surname, pnr);
        return found
                .filter(DcsPassenger::checkedIn)
                .orElseThrow(() -> new AppException(
                        ErrorCode.PASSENGER_NOT_IN_DCS,
                        "Пассажир " + surname + " (PNR " + pnr + ") не найден среди зарегистрированных на рейс "
                                + flightNumber + " на " + flightDate + " в системе DCS",
                        Map.of("flight_number", flightNumber, "pnr", pnr)));
    }

    public DcsPassenger findCheckedInByBooking(String rawPnr, String rawLastName) {
        String pnr = rawPnr == null ? "" : rawPnr.trim().toUpperCase(Locale.ROOT);
        String lastName = rawLastName == null ? "" : rawLastName.trim().toUpperCase(Locale.ROOT);
        if (!PNR_PATTERN.matcher(pnr).matches()) {
            throw new AppException(ErrorCode.BAD_REQUEST,
                    "Укажите корректный код бронирования (PNR: от 4 до 10 латинских букв или цифр)",
                    Map.of("pnr", "от 4 до 10 латинских букв или цифр"));
        }
        if (lastName.length() < 2) {
            throw new AppException(ErrorCode.BAD_REQUEST,
                    "Укажите фамилию пассажира (не менее 2 символов)",
                    Map.of("last_name", "не менее 2 символов"));
        }
        Optional<DcsPassenger> fromDb = ingest.findCheckedInPassengerByBooking(pnr, lastName);
        Optional<DcsPassenger> found = fromDb.isPresent()
                ? fromDb
                : client.findByBooking(pnr, lastName);
        return found
                .filter(DcsPassenger::checkedIn)
                .orElseThrow(() -> new AppException(
                        ErrorCode.PASSENGER_NOT_IN_DCS,
                        "Бронирование не найдено — проверьте код брони (PNR) и фамилию",
                        Map.of()));
    }

    public List<DcsPassenger> manifest(String flightNumber, LocalDate flightDate) {
        Map<String, DcsPassenger> merged = new LinkedHashMap<>();
        for (DcsPassenger p : client.manifest(flightNumber, flightDate)) {
            merged.put(p.surname() + "|" + p.pnr(), p);
        }
        for (DcsPassenger p : ingest.manifestForFlight(flightNumber, flightDate)) {
            merged.put(p.surname() + "|" + p.pnr(), p);
        }
        return new ArrayList<>(merged.values());
    }

    /** Возвращает зарегистрированных пассажиров рейса со штрихкодом и временем регистрации (БД + in-memory DCS). */
    public List<StoredCheckIn> checkInsForFlight(String flightNumber, LocalDate flightDate) {
        Map<String, StoredCheckIn> merged = new LinkedHashMap<>();
        for (DcsPassenger p : client.manifest(flightNumber, flightDate)) {
            String key = normKey(p.surname(), p.pnr());
            merged.put(key, new StoredCheckIn(
                    0, "", 0, 0, p.flightNumber(), p.flightDate(), "", "",
                    p.surname(), p.givenName(), "", "", "", p.phone(),
                    p.pnr(), p.seat(), "Y", "", p.provider(), null, null));
        }
        for (StoredCheckIn c : ingest.checkInsForFlight(flightNumber, flightDate)) {
            String key = normKey(c.surname(), c.pnr());
            merged.put(key, c);
        }
        return new ArrayList<>(merged.values());
    }

    private static String normKey(String surname, String pnr) {
        String s = surname == null ? "" : surname.trim().toUpperCase(Locale.ROOT);
        String p = pnr == null ? "" : pnr.trim().toUpperCase(Locale.ROOT);
        return s + "|" + p;
    }
}
