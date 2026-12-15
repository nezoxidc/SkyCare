package ru.skycare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.skycare.TestBarcodes.CONTRACT_SAMPLE;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import ru.skycare.auth.domain.Role;
import ru.skycare.caseflow.application.CaseDetails;
import ru.skycare.caseflow.application.Decision;
import ru.skycare.caseflow.application.VerifyResult;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceStatus;
import ru.skycare.common.ReasonCode;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.entitlement.domain.DayPart;
import ru.skycare.entitlement.domain.Entitlement;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.FlightFilter;
import ru.skycare.flight.domain.FlightStatus;
import ru.skycare.journal.domain.JournalEntry;
import ru.skycare.partner.hotel.application.Booking;
import ru.skycare.journal.domain.JournalEvent;
import ru.skycare.report.application.Summary;

/** Сквозные сценарии контракта на реальных сервисах и репозиториях в памяти, без HTTP. */
class ScenarioTest {
    private static final LocalDate DAY = LocalDate.of(2026, 10, 20);
    private static final String LATE_DELAY = "2026-10-20T20:00:00";   // 330 мин: отель/трансфер уже не положены

    private final TestApp app = new TestApp();

    private static ServiceOrder of(CaseDetails d, ServiceType type) {
        return d.services().stream().filter(s -> s.serviceType() == type).findFirst().orElseThrow();
    }

    private static ErrorCode codeOf(Runnable action) {
        return assertThrows(AppException.class, action::run).code();
    }

    private VerifyResult verify(ServiceType type) {
        return app.verifier.verify(CONTRACT_SAMPLE, type, "stand-1", "partner");
    }

    // ------------------------------------------------------------------ скан и права

    @Test
    void scanGivesEntitlementsAndIsIdempotent() {
        CaseDetails c = app.scans.scan(CONTRACT_SAMPLE);
        assertEquals("CASE-0001", c.caze().id());
        assertEquals(520, c.assessment().waitMinutes());
        assertEquals(DayPart.DAY, c.assessment().dayPart());
        Entitlement hotel = c.assessment().of(ServiceType.HOTEL);
        assertTrue(hotel.entitled());
        assertEquals(ReasonCode.FAP82_P99_HOTEL, hotel.reasonCode());
        assertEquals("Ожидание 8 ч 40 мин превышает порог 8 ч (дневное время)", hotel.explanation());

        String firstToken = c.caze().token();   // строка, а не ссылка: репозиторий в памяти отдаёт живой объект
        CaseDetails again = app.scans.scan(CONTRACT_SAMPLE);
        assertEquals(c.caze().id(), again.caze().id());
        assertNotEquals(firstToken, again.caze().token());   // токен перевыпущен
        assertEquals(1, app.reports.summary().casesTotal());
        assertEquals(1, app.counter.countFor("FL-1001"));
    }

    @Test
    void notDelayedFlightStillCreatesCaseWithoutEntitlements() {
        String code = TestBarcodes.standard("SIDOROV/PETR", "QWE1111", "SVO", "LED", "SU", "1500", 293, "010A");
        CaseDetails c = app.scans.scan(code);
        assertEquals(0, c.assessment().waitMinutes());
        assertFalse(c.assessment().of(ServiceType.HOTEL).entitled());
        AppException e = assertThrows(AppException.class,
                () -> app.ordering.order(c.caze().id(), ServiceType.HOTEL, "x"));
        assertEquals(ErrorCode.NOT_ENTITLED, e.code());
        assertEquals(409, e.code().httpStatus());
    }

    @Test
    void nightFlightUsesNightThreshold() {
        CaseDetails c = app.scans.scan(TestBarcodes.standard("NIGHT/MAN", "NGT0001", "LED", "KGD", "SU", "2100", 293, "001A"));
        assertEquals(DayPart.NIGHT, c.assessment().dayPart());
        assertEquals(390, c.assessment().waitMinutes());
        assertEquals("Ожидание 6 ч 30 мин превышает порог 6 ч (ночное время)",
                c.assessment().of(ServiceType.HOTEL).explanation());
    }

    @Test
    void unknownFlight() {
        String code = TestBarcodes.standard("A/B", "AAA1111", "LED", "SVO", "SU", "9999", 293, "001A");
        assertEquals(ErrorCode.FLIGHT_NOT_FOUND, codeOf(() -> app.scans.scan(code)));
    }

    @Test
    void unregisteredPassengerIsRejectedByDcs() {
        String forged = TestBarcodes.onSu1234("FAKE/PASSENGER", "XXX9999", "020F");
        AppException e = assertThrows(AppException.class, () -> app.scans.scan(forged));
        assertEquals(ErrorCode.PASSENGER_NOT_IN_DCS, e.code());
        assertEquals(404, e.code().httpStatus());
        assertEquals(3, app.dcsService.manifest("SU1234", DAY).size());
    }

    // ------------------------------------------------------------------ выдача и оказание

    @Test
    void issueAllThenRedeemOnlyOnce() {
        String caseId = app.scans.scan(CONTRACT_SAMPLE).caze().id();
        CaseDetails issued = app.ordering.issueAll(caseId, "terminal");
        assertEquals(3, issued.services().size());
        ServiceOrder hotel = of(issued, ServiceType.HOTEL);
        assertEquals(ServiceStatus.ISSUED, hotel.status());
        assertEquals("Аэро Плаза", hotel.providerName());
        assertEquals("BRN-0001", hotel.reference());
        assertEquals(1, app.quotaService.quota("HT-01", DAY).booked());

        assertEquals(3, app.ordering.issueAll(caseId, "terminal").services().size());   // ничего не дублируется
        assertEquals(ErrorCode.ALREADY_ISSUED, codeOf(() -> app.ordering.order(caseId, ServiceType.HOTEL, "x")));

        assertEquals(Decision.ALLOW, verify(ServiceType.HOTEL).decision());
        app.lifecycle.redeem(hotel.id(), "reception", "hotel");
        assertEquals(ErrorCode.ALREADY_REDEEMED, codeOf(() -> app.lifecycle.redeem(hotel.id(), null, "hotel")));
        VerifyResult second = verify(ServiceType.HOTEL);
        assertEquals(Decision.DENY, second.decision());
        assertEquals(ReasonCode.ALREADY_REDEEMED, second.reason());

        app.lifecycle.complete(hotel.id(), "hotel");
        assertEquals(ReasonCode.ALREADY_COMPLETED, verify(ServiceType.HOTEL).reason());
    }

    @Test
    void baggageIsReadyForPickupAfterRedeem() {
        CaseDetails c = app.ordering.issueAll(app.scans.scan(CONTRACT_SAMPLE).caze().id(), "t");
        app.lifecycle.redeem(of(c, ServiceType.BAGGAGE).id(), null, "storage");
        VerifyResult v = verify(ServiceType.BAGGAGE);
        assertEquals(Decision.ALLOW, v.decision());
        assertEquals(ReasonCode.READY_FOR_PICKUP, v.reason());
    }

    @Test
    void completeBeforeRedeemIsRejected() {
        CaseDetails c = app.ordering.issueAll(app.scans.scan(CONTRACT_SAMPLE).caze().id(), "t");
        String id = of(c, ServiceType.HOTEL).id();
        assertEquals(ErrorCode.INVALID_STATE, codeOf(() -> app.lifecycle.complete(id, "h")));
    }

    @Test
    void verifyWithoutScanIsDenied() {
        VerifyResult v = verify(ServiceType.HOTEL);
        assertEquals(Decision.DENY, v.decision());
        assertEquals(ReasonCode.CASE_NOT_FOUND, v.reason());
    }

    @Test
    void verifyEntitledButNotOrderedAsksForStaff() {
        app.scans.scan(CONTRACT_SAMPLE);
        assertEquals(ReasonCode.MANUAL_REQUIRED, verify(ServiceType.HOTEL).reason());
    }

    // ------------------------------------------------------------------ отказ, квота, ручной режим

    @Test
    void passengerRefusalReturnsRoomToQuota() {
        String caseId = app.scans.scan(CONTRACT_SAMPLE).caze().id();
        CaseDetails issued = app.ordering.issueAll(caseId, "t");
        CaseDetails after = app.ordering.refuse(caseId, of(issued, ServiceType.HOTEL).id(), "passenger");
        assertEquals(ServiceStatus.CANCELLED, of(after, ServiceType.HOTEL).status());
        assertEquals(ReasonCode.PASSENGER_REFUSED, of(after, ServiceType.HOTEL).reasonCode());
        assertEquals(0, app.quotaService.quota("HT-01", DAY).booked());
        assertEquals(ServiceStatus.ISSUED, app.ordering.order(caseId, ServiceType.HOTEL, "passenger").status());
    }

    @Test
    void cannotRefuseForeignService() {
        String a = app.scans.scan(CONTRACT_SAMPLE).caze().id();
        String b = app.scans.scan(TestBarcodes.onSu1234("PETROV/OLEG", "PTR2222", "013B")).caze().id();
        ServiceOrder hotelOfA = of(app.ordering.issueAll(a, "t"), ServiceType.HOTEL);
        assertEquals(ErrorCode.SERVICE_NOT_FOUND, codeOf(() -> app.ordering.refuse(b, hotelOfA.id(), "x")));
    }

    @Test
    void noQuotaGoesToManualMode() {
        app.quotaService.setQuota("HT-01", DAY, 1, "hotel");
        ServiceOrder first = app.ordering.order(app.scans.scan(CONTRACT_SAMPLE).caze().id(), ServiceType.HOTEL, "t");
        String second = app.scans.scan(TestBarcodes.onSu1234("PETROV/OLEG", "PTR2222", "013B")).caze().id();
        ServiceOrder manual = app.ordering.order(second, ServiceType.HOTEL, "t");
        assertEquals(ServiceStatus.ISSUED, first.status());
        assertEquals(ServiceStatus.MANUAL_REQUIRED, manual.status());
        assertEquals(ReasonCode.NO_QUOTA, manual.reasonCode());
        assertEquals(1, app.reports.summary().manualRequired());
        assertEquals(ErrorCode.QUOTA_BELOW_BOOKED, codeOf(() -> app.quotaService.setQuota("HT-01", DAY, 0, "hotel")));
    }

    @Test
    void parallelOrdersNeverExceedQuota() throws Exception {
        app.quotaService.setQuota("HT-01", DAY, 3, "hotel");
        List<String> caseIds = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String seat = (10 + i) + "A";
            app.dcs.register(new DcsPassenger("SU1234", DAY, "PAX" + i, "TEST", "PNR000" + i, seat, true,
                    DcsProvider.ASTRA_DCS));
            caseIds.add(app.scans.scan(TestBarcodes.onSu1234("PAX" + i + "/TEST", "PNR000" + i, "0" + seat))
                    .caze().id());
        }
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<ServiceStatus>> results = new ArrayList<>();
            for (String id : caseIds) {
                Callable<ServiceStatus> task = () -> app.ordering.order(id, ServiceType.HOTEL, "t").status();
                results.add(pool.submit(task));
            }
            int issued = 0, manual = 0;
            for (Future<ServiceStatus> f : results) {
                if (f.get() == ServiceStatus.ISSUED) issued++; else manual++;
            }
            assertEquals(3, issued);
            assertEquals(7, manual);
            assertEquals(3, app.quotaService.quota("HT-01", DAY).booked());
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ задержка

    @Test
    void reducedDelayCancelsUnredeemedServicesOnly() {
        CaseDetails c = app.ordering.issueAll(app.scans.scan(CONTRACT_SAMPLE).caze().id(), "t");
        app.lifecycle.redeem(of(c, ServiceType.HOTEL).id(), null, "hotel");   // отель уже оказан

        app.flightService.updateDelay("FL-1001", LocalDateTime.parse(LATE_DELAY), DelaySource.MANUAL, "борт быстрее", "airline");

        CaseDetails after = app.query.details(c.caze().id());
        assertEquals(ServiceStatus.REDEEMED, of(after, ServiceType.HOTEL).status());   // не тронут
        assertEquals(ServiceStatus.CANCELLED, of(after, ServiceType.TRANSFER).status());
        assertEquals(ReasonCode.DELAY_REDUCED, of(after, ServiceType.TRANSFER).reasonCode());
        assertEquals(ServiceStatus.ISSUED, of(after, ServiceType.BAGGAGE).status());   // 330 мин > 120
        assertEquals(1, app.quotaService.quota("HT-01", DAY).booked());                // оказанный номер остаётся занятым
        assertEquals(ReasonCode.SERVICE_CANCELLED, verify(ServiceType.TRANSFER).reason());
    }

    @Test
    void reducedDelayReturnsRoomToQuota() {
        app.ordering.issueAll(app.scans.scan(CONTRACT_SAMPLE).caze().id(), "t");
        assertEquals(1, app.quotaService.quota("HT-01", DAY).booked());
        app.flightService.updateDelay("FL-1001", LocalDateTime.parse(LATE_DELAY), null, null, "airline");
        assertEquals(0, app.quotaService.quota("HT-01", DAY).booked());
    }

    @Test
    void delayBeforeScheduleIsInvalid() {
        AppException e = assertThrows(AppException.class, () -> app.flightService.updateDelay("FL-1001",
                LocalDateTime.parse("2026-10-20T10:00:00"), DelaySource.MANUAL, null, "a"));
        assertEquals(ErrorCode.INVALID_DELAY, e.code());
        assertEquals(422, e.code().httpStatus());
    }

    @Test
    void flightListFilters() {
        assertEquals(3, app.flightService.list(FlightFilter.none()).size());
        assertEquals(2, app.flightService.list(new FlightFilter(DAY, FlightStatus.DELAYED, null)).size());
        assertEquals(1, app.flightService.list(new FlightFilter(null, null, "KGD")).size());   // LED→KGD
        assertEquals(ErrorCode.FLIGHT_NOT_FOUND, codeOf(() -> app.flightService.get("FL-9999")));
    }

    // ------------------------------------------------------------------ доступ

    @Test
    void caseTokenGuardsAccess() {
        CaseDetails a = app.scans.scan(CONTRACT_SAMPLE);
        CaseDetails b = app.scans.scan(TestBarcodes.onSu1234("PETROV/OLEG", "PTR2222", "013B"));
        String tokenA = "Bearer " + a.caze().token();

        assertEquals("passenger", app.caseAccess.requireAccess(tokenA, a.caze().id()));
        assertEquals(ErrorCode.FORBIDDEN, codeOf(() -> app.caseAccess.requireAccess(tokenA, b.caze().id())));
        assertEquals(ErrorCode.UNAUTHORIZED, codeOf(() -> app.caseAccess.requireAccess("Bearer nope", a.caze().id())));
        assertEquals(ErrorCode.UNAUTHORIZED, codeOf(() -> app.caseAccess.requireAccess(null, a.caze().id())));
    }

    @Test
    void caseTokenExpiresAndRescanRenewsIt() {
        CaseDetails a = app.scans.scan(CONTRACT_SAMPLE);
        String header = "Bearer " + a.caze().token();
        app.clock.advance(Duration.ofMinutes(31));
        assertEquals(ErrorCode.CASE_EXPIRED, codeOf(() -> app.caseAccess.requireAccess(header, a.caze().id())));

        String fresh = "Bearer " + app.scans.scan(CONTRACT_SAMPLE).caze().token();
        assertEquals("passenger", app.caseAccess.requireAccess(fresh, a.caze().id()));
        assertEquals(ErrorCode.UNAUTHORIZED, codeOf(() -> app.caseAccess.requireAccess(header, a.caze().id())));
    }

    @Test
    void staffAndRolesAreChecked() {
        String caseId = app.scans.scan(CONTRACT_SAMPLE).caze().id();
        String airline = "Bearer " + app.auth.login("airline", "demo").accessToken();
        String terminal = "Bearer " + app.auth.login("terminal", "demo").accessToken();
        String admin = "Bearer " + app.auth.login("admin", "demo").accessToken();

        assertEquals("airline", app.caseAccess.requireAccess(airline, caseId));
        assertEquals("admin", app.caseAccess.requireAccess(admin, caseId));
        assertEquals(ErrorCode.FORBIDDEN, codeOf(() -> app.caseAccess.requireAccess(terminal, caseId)));

        app.access.require(admin, Role.HOTEL);   // админ проходит везде
        assertEquals(ErrorCode.FORBIDDEN, codeOf(() -> app.access.require(airline, Role.HOTEL)));
        assertEquals(ErrorCode.UNAUTHORIZED, codeOf(() -> app.auth.login("airline", "wrong")));
        assertEquals(ErrorCode.UNAUTHORIZED, codeOf(() -> app.auth.login("nobody", "demo")));
    }

    // ------------------------------------------------------------------ журнал, брони, сводка

    @Test
    void journalRecordsWhoAndWhy() {
        String caseId = app.scans.scan(CONTRACT_SAMPLE).caze().id();
        app.ordering.issueAll(caseId, "terminal");
        List<JournalEntry> all = app.journal.query(null, null, null);
        assertEquals(JournalEvent.SERVICE_ISSUED, all.get(0).event());                    // новые сверху
        assertEquals(JournalEvent.CASE_CREATED, all.get(all.size() - 1).event());
        assertEquals("system", all.get(all.size() - 1).actor());
        assertEquals(1, app.journal.query("FL-1001", ServiceType.HOTEL, null).stream()
                .filter(e -> e.event() == JournalEvent.SERVICE_ISSUED).count());
        assertEquals(2, app.journal.query(null, null, 2).size());
    }

    @Test
    void delayChangeIsLoggedBeforeItsCancellations() {
        app.ordering.issueAll(app.scans.scan(CONTRACT_SAMPLE).caze().id(), "t");
        app.flightService.updateDelay("FL-1001", LocalDateTime.parse(LATE_DELAY), DelaySource.BOARD, "борт", "airline");
        List<JournalEntry> log = app.journal.query("FL-1001", null, null);   // новые сверху
        int cancelled = indexOf(log, JournalEvent.SERVICE_CANCELLED);
        int updated = indexOf(log, JournalEvent.FLIGHT_DELAY_UPDATED);
        assertTrue(cancelled >= 0 && updated > cancelled);
        assertEquals("airline", log.get(updated).actor());
        assertEquals("Задержка 330 мин (board): борт", log.get(updated).details());
    }

    private static int indexOf(List<JournalEntry> log, JournalEvent event) {
        for (int i = 0; i < log.size(); i++) if (log.get(i).event() == event) return i;
        return -1;
    }

    @Test
    void hotelBookingsListContainsOnlyThisHotel() {
        app.ordering.issueAll(app.scans.scan(CONTRACT_SAMPLE).caze().id(), "t");
        List<Booking> list = app.bookings.bookings("HT-01", null);
        assertEquals(1, list.size());
        assertEquals("BRN-0001", list.get(0).reference());
        assertEquals("IVANOV", list.get(0).surname());
        assertEquals("SU1234", list.get(0).flightNumber());
        assertEquals(0, app.bookings.bookings("HT-01", ServiceStatus.REDEEMED).size());
        assertEquals(ErrorCode.HOTEL_NOT_FOUND, codeOf(() -> app.bookings.bookings("HT-99", null)));
    }

    @Test
    void summaryCounts() {
        CaseDetails c = app.ordering.issueAll(app.scans.scan(CONTRACT_SAMPLE).caze().id(), "t");
        app.lifecycle.redeem(of(c, ServiceType.HOTEL).id(), null, "hotel");
        Summary s = app.reports.summary();
        assertEquals(2, s.flightsDelayed());
        assertEquals(1, s.casesTotal());
        assertEquals(3, s.servicesIssued());
        assertEquals(1, s.servicesRedeemed());
        assertEquals(1, s.byServiceType().get(ServiceType.HOTEL));
    }
}
