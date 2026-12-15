package ru.skycare.dcs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import ru.skycare.TestEvents;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.dcs.application.DcsIngestService;
import ru.skycare.dcs.application.DcsService;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.StoredCheckIn;
import ru.skycare.dcs.infra.InMemoryDcsClient;
import ru.skycare.dcs.infra.InMemoryIngestRepository;
import ru.skycare.flight.application.FlightService;
import ru.skycare.flight.infra.InMemoryFlightRepository;

/**
 * Автономные юнит-тесты приёма потока DCS на мок-данных (не зависят от демо-данных или внешней БД).
 * Проверяют правило: DCS не создаёт рейсы — рейс должен быть предварительно загружен сотрудником авиакомпании.
 */
class DcsIngestServiceTest {

    private final InMemoryFlightRepository flights = new InMemoryFlightRepository();
    private final FlightService flightService = new FlightService(flights, new TestEvents());
    private final InMemoryIngestRepository repo = new InMemoryIngestRepository(flights);
    private final InMemoryDcsClient dcsClient = new InMemoryDcsClient();
    private final DcsIngestService ingest = new DcsIngestService(repo, dcsClient);
    private final DcsService dcsService = new DcsService(dcsClient, repo);

    private void uploadMockFlight(LocalDate date) {
        flightService.uploadFlight("S7", "S71042", date, "DME", "OVB",
                date.atTime(10, 15), null, "airline");
    }

    private static IngestPassenger mockPassenger(String surname, String docNo, String citizenship) {
        return new IngestPassenger("PAX-1", surname, "ALEX", null,
                LocalDate.of(1992, 5, 14), "M", citizenship, "FOREIGN_PASSPORT", docNo, "+79990001122", "a@b.test");
    }

    private static IngestCheckIn mockCheckIn(String eventId, LocalDate date,
                                             IngestPassenger pax, String pnr, String seat) {
        String bc = String.format("M1%-20sE%-7sDMEOVBS7 1042 %03dY%-4s0001 00",
                pax.surname() + "/" + pax.givenName(), pnr, date.getDayOfYear(), seat);
        return new IngestCheckIn(eventId, "S71042", date, pax, pnr, seat, "Y", "0001", bc,
                DcsProvider.S7_DCS, LocalDateTime.now());
    }

    @Test
    void rejectsCheckInWhenFlightWasNotUploadedByAirline() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        IngestPassenger pax = mockPassenger("UNLISTED", "RU11223344", "RU");

        AppException err = assertThrows(AppException.class,
                () -> ingest.ingestCheckIn(mockCheckIn("EVT-NO-FLIGHT", tomorrow, pax, "PNR404", "10A")));
        assertEquals(ErrorCode.FLIGHT_NOT_FOUND, err.code());
        assertEquals(404, err.code().httpStatus());
        assertEquals(0, ingest.stats().flightsCount());
    }

    @Test
    void acceptsValidCheckInAfterAirlineUploadsFlight() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        uploadMockFlight(tomorrow);

        IngestPassenger pax = mockPassenger("KAZAKOV", "KZ9876543", "KZ");
        StoredCheckIn saved = ingest.ingestCheckIn(mockCheckIn("EVT-1", tomorrow, pax, "PNR001", "12A"));

        assertEquals("S71042", saved.flightNumber());
        assertEquals("KZ", saved.citizenship());
        assertEquals(1, ingest.stats().checkInsCount());
        assertEquals("KAZAKOV", dcsService.verifyCheckedIn("S71042", tomorrow, "KAZAKOV", "PNR001").surname());
    }

    @Test
    void rejectsDuplicateByEventIdAndByFlightPassengerPair() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        uploadMockFlight(tomorrow);
        IngestPassenger pax = mockPassenger("MULLER", "DE4455667", "DE");

        ingest.ingestCheckIn(mockCheckIn("EVT-DUP-1", tomorrow, pax, "PNR100", "04B"));

        AppException dupEvent = assertThrows(AppException.class,
                () -> ingest.ingestCheckIn(mockCheckIn("EVT-DUP-1", tomorrow, pax, "PNR100", "04B")));
        assertEquals(ErrorCode.DUPLICATE_CHECK_IN, dupEvent.code());
        assertEquals(409, dupEvent.code().httpStatus());

        AppException dupPaxOnFlight = assertThrows(AppException.class,
                () -> ingest.ingestCheckIn(mockCheckIn("EVT-DUP-2", tomorrow, pax, "PNR101", "05C")));
        assertEquals(ErrorCode.DUPLICATE_CHECK_IN, dupPaxOnFlight.code());
        assertEquals(2, ingest.stats().duplicatesRejected());
    }

    @Test
    void rejectsInvalidBirthdateAndBadRoute() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        assertEquals(ErrorCode.BAD_REQUEST,
                assertThrows(AppException.class, () -> flightService.uploadFlight(
                        "S7", "S71042", tomorrow, "DME", "DME", tomorrow.atTime(10, 0), null, "airline")).code());

        uploadMockFlight(tomorrow);
        IngestPassenger futureBirth = new IngestPassenger("P", "FUTURE", "MAN", null,
                LocalDate.of(3001, 1, 1), "M", "RU", "RU_PASSPORT", "4500123456", null, null);
        assertEquals(ErrorCode.BAD_REQUEST,
                assertThrows(AppException.class,
                        () -> ingest.ingestCheckIn(mockCheckIn("EVT-BAD", tomorrow, futureBirth, "PNR9", "1A")))
                        .code());
    }

    @Test
    void batchSeparatesAcceptedDuplicatesAndInvalidItems() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        uploadMockFlight(tomorrow);

        IngestPassenger p1 = mockPassenger("ONE", "DOC100", "RU");
        IngestPassenger p2 = mockPassenger("TWO", "DOC200", "UZ");
        IngestPassenger bad = new IngestPassenger("P", "BAD", "X", null,
                LocalDate.of(1990, 1, 1), "X", "RU", "RU_PASSPORT", "DOC300", null, null);

        DcsIngestService.BatchSummary sum = ingest.ingestCheckInsBatch(List.of(
                mockCheckIn("B-1", tomorrow, p1, "PNR1", "1A"),
                mockCheckIn("B-1", tomorrow, p1, "PNR1", "1A"),
                mockCheckIn("B-2", tomorrow, p2, "PNR2", "2A"),
                mockCheckIn("B-3", tomorrow, bad, "PNR3", "3A")));

        assertEquals(4, sum.total());
        assertEquals(2, sum.accepted());
        assertEquals(1, sum.duplicates());
        assertEquals(1, sum.failed());
    }
}
