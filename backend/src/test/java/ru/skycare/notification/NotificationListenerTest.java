package ru.skycare.notification;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import ru.skycare.boardingpass.domain.BoardingPass;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrderEvents;
import ru.skycare.caseflow.infra.InMemoryCaseRepository;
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
import ru.skycare.notification.application.NotificationListener;
import ru.skycare.notification.infra.HttpNotificationGateway;

class NotificationListenerTest {

    private record Sent(String channel, String recipient, String message, String flightNumber, String caseId) {}

    @Test
    void dispatchesFallbackNotificationsWhenNoPhoneKnown() {
        List<Sent> sent = new ArrayList<>();
        NotificationListener listener = new NotificationListener(
                (ch, rec, msg, fl, cid) -> sent.add(new Sent(ch, rec, msg, fl, cid)));

        listener.on(new FlightEvents.FlightDelayUpdated(
                "FL-1", "S71042", 420, DelaySource.MANUAL, "Погода", "airline"));

        assertEquals(1, sent.size());
        assertEquals("sms", sent.get(0).channel());
        assertEquals("flight:S71042", sent.get(0).recipient());
        assertEquals("S71042", sent.get(0).flightNumber());
        assertNull(sent.get(0).caseId());
        assertTrue(sent.get(0).message().contains("420"));

        ServiceOrderEvents.Ctx ctx = new ServiceOrderEvents.Ctx(
                "CASE-0001", "SRV-0001", ServiceType.HOTEL, "FL-1", "S71042");
        listener.on(new ServiceOrderEvents.ServiceIssued(ctx, "passenger", "Аэро Плаза", "BRN-0001"));

        assertEquals(2, sent.size());
        assertEquals("push", sent.get(1).channel());
        assertEquals("case:CASE-0001", sent.get(1).recipient());
        assertEquals("S71042", sent.get(1).flightNumber());
        assertEquals("CASE-0001", sent.get(1).caseId());
        assertTrue(sent.get(1).message().contains("BRN-0001"));
    }

    @Test
    void sendsNotificationsDirectlyToPassengerPhoneFromBoardingPass() {
        LocalDate d = LocalDate.of(2026, 12, 16);
        InMemoryFlightRepository flights = new InMemoryFlightRepository();
        flights.save(new Flight("FL-99", "S7", "S71042", d, "DME", "OVB", d.atTime(10, 0)));

        InMemoryDcsClient dcsClient = new InMemoryDcsClient();
        dcsClient.register(new DcsPassenger("S71042", d, "SMIRNOV", "ARTEM", "PNR111", "12A",
                true, DcsProvider.S7_DCS, "+79161234567"));
        DcsService dcs = new DcsService(dcsClient, new InMemoryIngestRepository(flights));

        InMemoryCaseRepository cases = new InMemoryCaseRepository();
        BoardingPass bp = new BoardingPass("SMIRNOV", "ARTEM", "PNR111", "DME", "OVB",
                "S7", "S71042", d, "12A", "Y", "001", "+79161234567");
        cases.insertIfAbsent(Case.open("CASE-0009", "tok", "FL-99", bp, LocalDateTime.now(), Duration.ofMinutes(30)));

        List<Sent> sent = new ArrayList<>();
        NotificationListener listener = new NotificationListener(
                (ch, rec, msg, fl, cid) -> sent.add(new Sent(ch, rec, msg, fl, cid)),
                cases, flights, dcs);

        listener.on(new FlightEvents.FlightDelayUpdated(
                "FL-99", "S71042", 500, DelaySource.MANUAL, "Туман", "airline"));
        assertEquals(1, sent.size());
        assertEquals("sms", sent.get(0).channel());
        assertEquals("+79161234567", sent.get(0).recipient());

        ServiceOrderEvents.Ctx ctx = new ServiceOrderEvents.Ctx(
                "CASE-0009", "SRV-0009", ServiceType.HOTEL, "FL-99", "S71042");
        listener.on(new ServiceOrderEvents.ServiceIssued(ctx, "passenger", "Аэро Плаза", "BRN-0009"));
        assertEquals(2, sent.size());
        assertEquals("sms", sent.get(1).channel());
        assertEquals("+79161234567", sent.get(1).recipient());
    }

    @Test
    void blankUrlGatewayIsSafeNoOp() {
        HttpNotificationGateway gw = new HttpNotificationGateway("   ", new ObjectMapper());
        assertDoesNotThrow(() -> gw.send("sms", "+79161234567", "Delay notice", "S71042", null));
    }
}
