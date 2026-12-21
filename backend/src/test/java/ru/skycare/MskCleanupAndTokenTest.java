package ru.skycare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.skycare.boardingpass.domain.BoardingPass;
import ru.skycare.caseflow.application.CaseDetails;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrderEvents;
import ru.skycare.caseflow.infra.InMemoryCaseRepository;
import ru.skycare.common.time.MoscowTime;
import ru.skycare.config.DepartedFlightCleanupJob;
import ru.skycare.dcs.application.DcsService;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.infra.InMemoryDcsClient;
import ru.skycare.dcs.infra.InMemoryIngestRepository;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.Flight;
import ru.skycare.flight.domain.FlightEvents;
import ru.skycare.flight.infra.InMemoryFlightRepository;
import ru.skycare.flight.infra.JdbcFlightRepository;
import ru.skycare.notification.application.NotificationChannel;
import ru.skycare.notification.application.NotificationDispatcher;
import ru.skycare.notification.application.NotificationListener;
import ru.skycare.notification.application.NotificationMessage;
import ru.skycare.notification.infra.TelegramBotNotificationChannel;

/**
 * Тесты московского времени (Europe/Moscow), скрытия и автоочистки вылетевших рейсов,
 * переиспользования активного case_token на /scan/booking и метаданных уведомлений для Telegram-бота.
 */
class MskCleanupAndTokenTest {

    @Test
    void moscowTimeConvertsLocalDateTimeWithUtcPlus3() {
        assertEquals("Europe/Moscow", MoscowTime.ZONE.getId());
        LocalDateTime msk = LocalDateTime.of(2026, 12, 21, 18, 30, 0);
        OffsetDateTime odt = MoscowTime.toOffsetDateTime(msk);
        assertEquals(ZoneOffset.ofHours(3), odt.getOffset());
        assertEquals(Instant.parse("2026-12-21T15:30:00Z"), odt.toInstant());
        assertEquals(msk, MoscowTime.fromInstant(Instant.parse("2026-12-21T15:30:00Z")));
    }

    @Test
    void departedOnTimeFlightDeletedAndCasePrunedWhileDelayedFutureFlightSurvives() {
        // Фиксированное московское время: 2026-12-21 15:00 МСК (= 12:00 UTC)
        Clock fixedMsk = Clock.fixed(Instant.parse("2026-12-21T12:00:00Z"), MoscowTime.ZONE);
        InMemoryFlightRepository flights = new InMemoryFlightRepository(fixedMsk);
        InMemoryCaseRepository cases = new InMemoryCaseRepository();
        LocalDate day = LocalDate.of(2026, 12, 21);

        // 1. Вылетевший вовремя рейс (14:00 МСК <= 15:00 МСК) -> должен скрыться и удалиться вместе с кейсом
        Flight departedOnTime = new Flight("FL-1", "S7", "S71001", day, "DME", "LED", day.atTime(14, 0));
        flights.save(departedOnTime);

        // 2. Задержанный рейс: плановый вылет 13:00 уже прошёл, но фактический 19:00 МСК ещё в будущем -> НЕ удалять!
        Flight delayedFuture = new Flight("FL-2", "S7", "S71002", day, "DME", "OVB", day.atTime(13, 0));
        delayedFuture.applyDelay(day.atTime(19, 0), DelaySource.MANUAL, "Погода");
        flights.save(delayedFuture);

        // 3. Будущий рейс в пределах 2-дневного (48ч) окна (2026-12-22 18:00 МСК, +27ч) -> виден в findAll() и НЕ удаляется cleanup
        Flight dayTwoFlight = new Flight("FL-3", "S7", "S71003", day.plusDays(1), "DME", "AER", day.plusDays(1).atTime(18, 0));
        flights.save(dayTwoFlight);

        // 4. Будущий рейс за пределами 48ч окна (2026-12-24 10:00 МСК, +67ч) -> скрыт в findAll(), но НЕ удаляется cleanup
        Flight farFuture = new Flight("FL-5", "S7", "S71005", day.plusDays(3), "DME", "SVX", day.plusDays(3).atTime(10, 0));
        flights.save(farFuture);

        // 5. Задержанный рейс, у которого И фактический вылет уже прошёл (14:55 <= 15:00) -> удалить
        Flight delayedDeparted = new Flight("FL-4", "S7", "S71004", day, "DME", "KZN", day.atTime(12, 0));
        delayedDeparted.applyDelay(day.atTime(14, 55), DelaySource.MANUAL, "Тех");
        flights.save(delayedDeparted);

        // Открываем кейсы на FL-1 и FL-2
        BoardingPass bp1 = new BoardingPass("IVANOV", "IVAN", "PNR001", "DME", "LED", "S7", "S71001", day, "1A", "Y", "001", "+79990000001");
        BoardingPass bp2 = new BoardingPass("PETROV", "PETR", "PNR002", "DME", "OVB", "S7", "S71002", day, "2B", "Y", "002", "+79990000002");
        cases.insertIfAbsent(Case.open("CASE-1", "tok-1", "FL-1", bp1, day.atTime(13, 0), Duration.ofHours(12)));
        cases.insertIfAbsent(Case.open("CASE-2", "tok-2", "FL-2", bp2, day.atTime(13, 0), Duration.ofHours(12)));

        // findAll() возвращает только рейсы в 2-дневном окне (15:00 21.12, 15:00 23.12] — здесь FL-2 и FL-3
        List<Flight> visible = flights.findAll();
        assertEquals(2, visible.size());
        assertEquals(List.of("FL-2", "FL-3"), visible.stream().map(Flight::id).toList());

        // Запуск джобы очистки
        DepartedFlightCleanupJob job = new DepartedFlightCleanupJob(flights, cases, fixedMsk);
        int deletedCount = job.cleanupDepartedFlights();
        assertEquals(2, deletedCount);

        assertTrue(flights.findById("FL-1").isEmpty());
        assertTrue(flights.findById("FL-4").isEmpty());
        assertTrue(flights.findById("FL-2").isPresent(), "Задержанный рейс с будущим actual_departure нельзя удалять");
        assertTrue(flights.findById("FL-3").isPresent(), "Рейс на 2-й день нельзя удалять");
        assertTrue(flights.findById("FL-5").isPresent(), "Будущий рейс за пределами 48ч окна нельзя удалять");

        // Кейс вылетевшего FL-1 удалён полностью (включая индекс токена), кейс FL-2 сохранён
        assertTrue(cases.findById("CASE-1").isEmpty());
        assertTrue(cases.findByToken("tok-1").isEmpty());
        assertTrue(cases.findById("CASE-2").isPresent());
        assertTrue(cases.findByToken("tok-2").isPresent());
    }

    @Test
    @SuppressWarnings("unchecked")
    void jdbcFlightRepositoryUsesMoscowTimeForWindowAndDeleteDeparted() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Clock fixedMsk = Clock.fixed(Instant.parse("2026-12-21T12:00:00Z"), MoscowTime.ZONE);
        JdbcFlightRepository repo = new JdbcFlightRepository(jdbc, fixedMsk);

        List<String> capturedSql = new ArrayList<>();
        List<Object[]> capturedArgs = new ArrayList<>();
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            capturedSql.add(sql);
            Object[] varargs = new Object[inv.getArguments().length - 2];
            for (int i = 2; i < inv.getArguments().length; i++) {
                varargs[i - 2] = inv.getArgument(i);
            }
            capturedArgs.add(varargs);
            if (sql.startsWith("DELETE FROM data.flights")) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getLong("id")).thenReturn(42L);
                RowMapper<String> mapper = inv.getArgument(1, RowMapper.class);
                return List.of(mapper.mapRow(rs, 0));
            }
            return List.of();
        });

        repo.findAll();
        assertEquals(1, capturedSql.size());
        String selectSql = capturedSql.get(0);
        assertTrue(selectSql.contains("AT TIME ZONE 'Europe/Moscow'"));
        assertFalse(selectSql.contains("AT TIME ZONE 'UTC'"));
        assertTrue(selectSql.contains("COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) > ?"));
        assertTrue(selectSql.contains("COALESCE(d.new_departure_time, f.actual_departure, f.scheduled_departure) <= ?"));

        // 12:00Z = 15:00+03:00 МСК; +48ч (2 дня) = 2026-12-23T15:00+03:00
        OffsetDateTime fromArg = (OffsetDateTime) capturedArgs.get(0)[0];
        OffsetDateTime toArg = (OffsetDateTime) capturedArgs.get(0)[1];
        assertEquals(OffsetDateTime.parse("2026-12-21T15:00:00+03:00"), fromArg);
        assertEquals(OffsetDateTime.parse("2026-12-23T15:00:00+03:00"), toArg);

        List<String> deleted = repo.deleteDepartedBefore(LocalDateTime.of(2026, 12, 21, 15, 0));
        assertEquals(List.of("FL-42"), deleted);
        String deleteSql = capturedSql.get(1);
        assertTrue(deleteSql.contains("DELETE FROM data.flights WHERE COALESCE(actual_departure, scheduled_departure) <= ? RETURNING id"));
        assertEquals(OffsetDateTime.parse("2026-12-21T15:00:00+03:00"), capturedArgs.get(1)[0]);
    }

    @Test
    void scanByBookingReusesActiveTokenAcrossBotAndWebWhileBcbpScanStillRotates() {
        TestApp app = new TestApp();

        // Первый вход через Telegram-бота по PNR + фамилии
        CaseDetails botLogin = app.scans.scanByBooking("ABC1234", "IVANOV");
        String firstToken = botLogin.caze().token();
        assertNotNull(firstToken);

        // Повторный вход с веб-сайта /passenger — переиспользует ТОТ ЖЕ активный токен (бот не вылетает с 401!)
        CaseDetails webLogin = app.scans.scanByBooking("abc1234", "ivanov");
        assertEquals(botLogin.caze().id(), webLogin.caze().id());
        assertEquals(firstToken, webLogin.caze().token());
        assertEquals("passenger", app.caseAccess.requireAccess("Bearer " + firstToken, botLogin.caze().id()));

        // По истечении TTL (в TestApp = 30 мин) повторный /scan/booking выпускает свежий токен
        app.clock.advance(Duration.ofMinutes(31));
        CaseDetails renewedAfterExpiry = app.scans.scanByBooking("ABC1234", "IVANOV");
        assertEquals(botLogin.caze().id(), renewedAfterExpiry.caze().id());
        assertNotEquals(firstToken, renewedAfterExpiry.caze().token());
        String secondToken = renewedAfterExpiry.caze().token();
        assertEquals("passenger", app.caseAccess.requireAccess("Bearer " + secondToken, botLogin.caze().id()));

        // При этом скан штрихкода BCBP (POST /api/v1/scan) по-прежнему ротирует токен
        CaseDetails bcbpRescan = app.scans.scan(TestBarcodes.CONTRACT_SAMPLE);
        assertEquals(botLogin.caze().id(), bcbpRescan.caze().id());
        assertNotEquals(secondToken, bcbpRescan.caze().token());
    }

    @Test
    void notificationPayloadMetadataContainsRoutingFieldsForTelegramBot() throws Exception {
        LocalDate day = LocalDate.of(2026, 12, 21);
        InMemoryFlightRepository flights = new InMemoryFlightRepository(
                Clock.fixed(Instant.parse("2026-12-21T12:00:00Z"), MoscowTime.ZONE));
        flights.save(new Flight("FL-77", "S7", "S71042", day, "DME", "OVB", day.atTime(18, 0)));

        InMemoryDcsClient dcsClient = new InMemoryDcsClient();
        dcsClient.register(new DcsPassenger("S71042", day, "SMIRNOV", "ARTEM", "PNR777", "12A",
                true, DcsProvider.S7_DCS, "+79161234567"));
        DcsService dcs = new DcsService(dcsClient, new InMemoryIngestRepository(flights));

        InMemoryCaseRepository cases = new InMemoryCaseRepository();
        BoardingPass bp = new BoardingPass("SMIRNOV", "ARTEM", "PNR777", "DME", "OVB",
                "S7", "S71042", day, "12A", "Y", "001", "+79161234567");
        cases.insertIfAbsent(Case.open("CASE-0077", "tok-77", "FL-77", bp, day.atTime(15, 0), Duration.ofHours(12)));

        List<NotificationMessage> captured = new ArrayList<>();
        NotificationChannel captureChannel = new NotificationChannel() {
            @Override public String name() { return "telegram"; }
            @Override public String label() { return "TG"; }
            @Override public String description() { return ""; }
            @Override public boolean isEnabled() { return true; }
            @Override public void send(NotificationMessage message) { captured.add(message); }
        };

        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

        List<String> webhookBodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook/notify", ex -> {
            webhookBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, 2);
            ex.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
            ex.close();
        });
        server.start();
        try {
            TelegramBotNotificationChannel tgChannel = new TelegramBotNotificationChannel(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook/notify", "", "", mapper);
            NotificationDispatcher dispatcher = new NotificationDispatcher(
                    List.of(captureChannel, tgChannel), "telegram");
            NotificationListener listener = new NotificationListener(dispatcher, cases, flights, dcs);

            listener.on(new FlightEvents.FlightDelayUpdated(
                    "FL-77", "S71042", 480, DelaySource.MANUAL, "Погода", "airline"));

            ServiceOrderEvents.Ctx ctx = new ServiceOrderEvents.Ctx(
                    "CASE-0077", "SRV-0077", ServiceType.HOTEL, "FL-77", "S71042");
            listener.on(new ServiceOrderEvents.ServiceIssued(ctx, "passenger", "Аэро Плаза", "BRN-0077"));

            assertEquals(2, captured.size());

            NotificationMessage delayMsg = captured.get(0);
            assertEquals("flight_delay", delayMsg.eventType());
            assertEquals("S71042", delayMsg.flightNumber());
            assertEquals(day, delayMsg.flightDate());
            assertEquals("+79161234567", delayMsg.phone());
            Map<String, Object> dm = delayMsg.metadata();
            assertEquals("FL-77", dm.get("flight_id"));
            assertEquals("S71042", dm.get("flight_number"));
            assertEquals("CASE-0077", dm.get("case_id"));
            assertEquals("+79161234567", dm.get("phone"));
            assertEquals("flight_delay", dm.get("event_type"));
            assertEquals(480, dm.get("delay_minutes"));

            NotificationMessage svcMsg = captured.get(1);
            assertEquals("service_issued", svcMsg.eventType());
            assertEquals("S71042", svcMsg.flightNumber());
            Map<String, Object> sm = svcMsg.metadata();
            assertEquals("FL-77", sm.get("flight_id"));
            assertEquals("S71042", sm.get("flight_number"));
            assertEquals("CASE-0077", sm.get("case_id"));
            assertEquals("+79161234567", sm.get("phone"));
            assertEquals("service_issued", sm.get("event_type"));
            assertEquals("hotel", sm.get("service_type"));

            long deadline = System.currentTimeMillis() + 3000;
            while (webhookBodies.size() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
            }
            assertEquals(2, webhookBodies.size());
            assertTrue(webhookBodies.stream().anyMatch(b ->
                    b.contains("\"flight_number\":\"S71042\"")
                            && b.contains("\"case_id\":\"CASE-0077\"")
                            && b.contains("\"delay_minutes\":480")
                            && b.contains("\"+79161234567\"")));
        } finally {
            server.stop(0);
        }
    }
}
