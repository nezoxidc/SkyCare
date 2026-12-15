package ru.skycare.dcs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.dcs.application.DcsIngestService;
import ru.skycare.dcs.application.DcsService;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestFlight;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.StoredCheckIn;
import ru.skycare.dcs.infra.InMemoryDcsClient;
import ru.skycare.dcs.infra.InMemoryIngestRepository;
import ru.skycare.flight.infra.InMemoryFlightRepository;

/**
 * Автономные юнит-тесты приёма потока DCS на мок-данных (не зависят от демо-данных или внешней БД).
 */
class DcsIngestServiceTest {

    private final InMemoryIngestRepository repo = new InMemoryIngestRepository();
    private final InMemoryDcsClient dcsClient = new InMemoryDcsClient();
    private final InMemoryFlightRepository flights = new InMemoryFlightRepository();
    private final DcsIngestService ingest = new DcsIngestService(repo, dcsClient, flights);
    private final DcsService dcsService = new DcsService(dcsClient, repo);

    private static IngestFlight mockFlight(LocalDate date) {
        return new IngestFlight("S71042", "S7", date, "DME", "OVB",
                date.atTime(10, 15), null, "A320neo", 180, "scheduled");
    }

    private static IngestPassenger mockPassenger(String surname, String docNo, String citizenship) {
        return new IngestPassenger("PAX-1", surname, "ALEX", null,
                LocalDate.of(1992, 5, 14), "M", citizenship, "FOREIGN_PASSPORT", docNo, "+79990001122", "a@b.test");
    }

    private static IngestCheckIn mockCheckIn(String eventId, LocalDate date, IngestFlight flight,
                                             IngestPassenger pax, String pnr, String seat) {
        String bc = String.format("M1%-20sE%-7sDMEOVBS7 1042 %03dY%-4s0001 00",
                pax.surname() + "/" + pax.givenName(), pnr, date.getDayOfYear(), seat);
        return new IngestCheckIn(eventId, "S71042", date, flight, pax, pnr, seat, "Y", "0001", bc,
                DcsProvider.S7_DCS, LocalDateTime.now());
    }

    @Test
    void acceptsValidCheckInAndExposesPassengerInDcs() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        IngestFlight fl = mockFlight(tomorrow);
        IngestPassenger pax = mockPassenger("KAZAKOV", "KZ9876543", "KZ");

        StoredCheckIn saved = ingest.ingestCheckIn(mockCheckIn("EVT-1", tomorrow, fl, pax, "PNR001", "12A"));

        assertEquals("S71042", saved.flightNumber());
        assertEquals("KZ", saved.citizenship());
        assertEquals(1, ingest.stats().checkInsCount());
        assertEquals("KAZAKOV", dcsService.verifyCheckedIn("S71042", tomorrow, "KAZAKOV", "PNR001").surname());
    }

    @Test
    void rejectsDuplicateByEventIdAndByFlightPassengerPair() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        IngestFlight fl = mockFlight(tomorrow);
        IngestPassenger pax = mockPassenger("MULLER", "DE4455667", "DE");

        ingest.ingestCheckIn(mockCheckIn("EVT-DUP-1", tomorrow, fl, pax, "PNR100", "04B"));

        AppException dupEvent = assertThrows(AppException.class,
                () -> ingest.ingestCheckIn(mockCheckIn("EVT-DUP-1", tomorrow, fl, pax, "PNR100", "04B")));
        assertEquals(ErrorCode.DUPLICATE_CHECK_IN, dupEvent.code());
        assertEquals(409, dupEvent.code().httpStatus());

        AppException dupPaxOnFlight = assertThrows(AppException.class,
                () -> ingest.ingestCheckIn(mockCheckIn("EVT-DUP-2", tomorrow, fl, pax, "PNR101", "05C")));
        assertEquals(ErrorCode.DUPLICATE_CHECK_IN, dupPaxOnFlight.code());
        assertEquals(2, ingest.stats().duplicatesRejected());
    }

    @Test
    void rejectsInvalidBirthdateAndBadRoute() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        IngestFlight badFlight = new IngestFlight("S71042", "S7", tomorrow, "DME", "DME",
                tomorrow.atTime(10, 0), null, "A320", 180, "scheduled");
        assertEquals(ErrorCode.BAD_REQUEST,
                assertThrows(AppException.class, () -> ingest.ingestFlight(badFlight)).code());

        IngestPassenger futureBirth = new IngestPassenger("P", "FUTURE", "MAN", null,
                LocalDate.of(3001, 1, 1), "M", "RU", "RU_PASSPORT", "4500123456", null, null);
        assertEquals(ErrorCode.BAD_REQUEST,
                assertThrows(AppException.class,
                        () -> ingest.ingestCheckIn(mockCheckIn("EVT-BAD", tomorrow, mockFlight(tomorrow), futureBirth, "PNR9", "1A")))
                        .code());
    }

    @Test
    void batchSeparatesAcceptedDuplicatesAndInvalidItems() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        IngestFlight fl = mockFlight(tomorrow);
        IngestPassenger p1 = mockPassenger("ONE", "DOC100", "RU");
        IngestPassenger p2 = mockPassenger("TWO", "DOC200", "UZ");
        IngestPassenger bad = new IngestPassenger("P", "BAD", "X", null,
                LocalDate.of(1990, 1, 1), "X", "RU", "RU_PASSPORT", "DOC300", null, null);

        DcsIngestService.BatchSummary sum = ingest.ingestCheckInsBatch(List.of(
                mockCheckIn("B-1", tomorrow, fl, p1, "PNR1", "1A"),
                mockCheckIn("B-1", tomorrow, fl, p1, "PNR1", "1A"),
                mockCheckIn("B-2", tomorrow, fl, p2, "PNR2", "2A"),
                mockCheckIn("B-3", tomorrow, fl, bad, "PNR3", "3A")));

        assertEquals(4, sum.total());
        assertEquals(2, sum.accepted());
        assertEquals(1, sum.duplicates());
        assertEquals(1, sum.failed());
    }
}
