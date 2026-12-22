package ru.skycare.notification;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import ru.skycare.notification.application.NotificationChannel;
import ru.skycare.notification.application.NotificationChannelInfo;
import ru.skycare.notification.application.NotificationDispatcher;
import ru.skycare.notification.application.NotificationMessage;
import ru.skycare.notification.infra.GenericWebhookNotificationChannel;
import ru.skycare.notification.infra.MaxBotNotificationChannel;
import ru.skycare.notification.infra.SmsGatewayNotificationChannel;
import ru.skycare.notification.infra.TelegramBotNotificationChannel;

class NotificationDispatcherTest {

    private static NotificationChannel stub(String name, boolean enabled, boolean fail, List<String> calls) {
        return new NotificationChannel() {
            @Override public String name() { return name; }
            @Override public String label() { return name.toUpperCase(); }
            @Override public String description() { return "desc-" + name; }
            @Override public boolean isEnabled() { return enabled; }
            @Override public void send(NotificationMessage message) {
                calls.add(name);
                if (fail) {
                    throw new RuntimeException("boom from " + name);
                }
            }
        };
    }

    @Test
    void filtersBySelectionSkipsDisabledAndIsolatesFailures() {
        List<String> calls = new ArrayList<>();
        NotificationDispatcher dispatcher = new NotificationDispatcher(
                List.of(
                        stub("sms", true, true, calls),
                        stub("telegram", true, false, calls),
                        stub("max", false, false, calls),
                        stub("webhook", true, false, calls)
                ),
                "sms, telegram, max"
        );

        NotificationMessage msg = new NotificationMessage(
                "+79991112233", "+79991112233", "S71042", LocalDate.of(2026, 12, 20),
                "flight_delay", "Задержка", "Рейс задержан", Map.of());

        assertDoesNotThrow(() -> dispatcher.dispatch(msg));
        // sms called (failed safely), telegram called, max disabled (skipped), webhook not selected (skipped)
        assertEquals(List.of("sms", "telegram"), calls);

        List<NotificationChannelInfo> statuses = dispatcher.channelStatuses();
        assertEquals(4, statuses.size());
        assertTrue(statuses.get(0).enabled() && statuses.get(0).selected());
        assertTrue(statuses.get(1).enabled() && statuses.get(1).selected());
        assertFalse(statuses.get(2).enabled());
        assertTrue(statuses.get(2).selected());
        assertTrue(statuses.get(3).enabled());
        assertFalse(statuses.get(3).selected());
    }

    @Test
    void gatewaySendAdapterPopulatesPhoneAndMetadata() {
        List<NotificationMessage> received = new ArrayList<>();
        NotificationChannel capture = new NotificationChannel() {
            @Override public String name() { return "telegram"; }
            @Override public String label() { return "TG"; }
            @Override public String description() { return ""; }
            @Override public boolean isEnabled() { return true; }
            @Override public void send(NotificationMessage message) { received.add(message); }
        };
        NotificationDispatcher dispatcher = new NotificationDispatcher(List.of(capture), "telegram");
        dispatcher.send("sms", "+79161234567", "Оформлен отель", "S71042", "CASE-001");

        assertEquals(1, received.size());
        NotificationMessage msg = received.get(0);
        assertEquals("+79161234567", msg.phone());
        assertEquals("service_issued", msg.eventType());
        assertEquals("S71042", msg.flightNumber());
        assertEquals("CASE-001", msg.metadata().get("case_id"));
    }

    @Test
    void concreteChannelsEnableFlagsAndHttpPostWork() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<String> paths = new CopyOnWriteArrayList<>();
        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            paths.add(ex.getRequestURI().getPath());
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, 2);
            ex.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            SmsGatewayNotificationChannel sms = new SmsGatewayNotificationChannel(base, mapper);
            TelegramBotNotificationChannel tgDisabled = new TelegramBotNotificationChannel("", "only-token", "", mapper);
            TelegramBotNotificationChannel tgWebhook = new TelegramBotNotificationChannel(base + "/tg", "", "", mapper);
            MaxBotNotificationChannel max = new MaxBotNotificationChannel(base + "/max", mapper);
            GenericWebhookNotificationChannel wh = new GenericWebhookNotificationChannel(base + "/wh", mapper);

            assertTrue(sms.isEnabled());
            assertFalse(tgDisabled.isEnabled());
            assertTrue(tgWebhook.isEnabled());
            assertTrue(max.isEnabled());
            assertTrue(wh.isEnabled());

            NotificationDispatcher dispatcher = new NotificationDispatcher(
                    List.of(sms, tgWebhook, max, wh), "sms,telegram,max,webhook");
            dispatcher.send("sms", "+79990001122", "Тестовое сообщение", "SU1234", null);

            long deadline = System.currentTimeMillis() + 3000;
            while (paths.size() < 4 && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
            }
            assertEquals(4, paths.size());
            assertTrue(paths.contains("/api/notifications/send"));
            assertTrue(paths.contains("/tg"));
            assertTrue(paths.contains("/max"));
            assertTrue(paths.contains("/wh"));
            assertTrue(bodies.stream().anyMatch(b -> b.contains("+79990001122")));
        } finally {
            server.stop(0);
        }
    }
}
