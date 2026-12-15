package ru.skycare.notification;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import ru.skycare.caseflow.domain.ServiceOrderEvents;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.DelaySource;
import ru.skycare.flight.domain.FlightEvents;
import ru.skycare.notification.application.NotificationListener;
import ru.skycare.notification.infra.HttpNotificationGateway;

class NotificationListenerTest {

    private record Sent(String channel, String recipient, String message, String flightNumber, String caseId) {}

    @Test
    void dispatchesNotificationsOnDelayAndServiceIssued() {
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
    void blankUrlGatewayIsSafeNoOp() {
        HttpNotificationGateway gw = new HttpNotificationGateway("   ", new ObjectMapper());
        assertDoesNotThrow(() -> gw.send("sms", "flight:S71042", "Delay notice", "S71042", null));
    }
}
