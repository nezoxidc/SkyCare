package ru.skycare.partner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.skycare.boardingpass.domain.BoardingPass;
import ru.skycare.caseflow.application.ProvisionerRegistry;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;
import ru.skycare.partner.baggage.application.BaggageProvisioner;
import ru.skycare.partner.client.application.PartnerEmulatorClient;
import ru.skycare.partner.client.infra.HttpPartnerEmulatorClient;
import ru.skycare.partner.hotel.application.HotelProvisioner;
import ru.skycare.partner.hotel.infra.InMemoryHotelRepository;
import ru.skycare.partner.hotel.infra.InMemoryQuotaRepository;
import ru.skycare.partner.transfer.application.TransferProvisioner;
import ru.skycare.report.domain.OperationsSnapshot;
import ru.skycare.report.infra.InMemoryOperationsRepository;

class PartnerEmulatorIntegrationTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;

    private final AtomicInteger hotelPostStatus = new AtomicInteger(200);
    private final AtomicInteger transferPostStatus = new AtomicInteger(200);
    private final AtomicInteger baggagePostStatus = new AtomicInteger(200);
    private final AtomicInteger hotelsGetStatus = new AtomicInteger(200);
    private final List<String> recordedPaths = new CopyOnWriteArrayList<>();
    private final List<String> recordedBodies = new CopyOnWriteArrayList<>();

    private Flight flight;
    private Case caze;

    @BeforeEach
    void setUp() throws IOException {
        LocalDate d = LocalDate.of(2026, 12, 16);
        flight = new Flight("FL-55", "S7", "S71042", d, "LED", "OVB", d.atTime(10, 0));
        BoardingPass bp = new BoardingPass("IVANOV", "IVAN", "PNR777", "LED", "OVB",
                "S7", "S71042", d, "12A", "Y", "001", "+79161234567");
        caze = Case.open("CASE-0055", "tok-55", "FL-55", bp, d.atTime(11, 0), Duration.ofMinutes(30));

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        server.createContext("/api/hotels", ex -> {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            String reqBody = readBody(ex);
            recordedPaths.add(method + " " + path);
            recordedBodies.add(reqBody);

            if ("GET".equals(method) && "/api/hotels".equals(path)) {
                int st = hotelsGetStatus.get();
                if (st != 200) {
                    sendJson(ex, st, "{\"detail\":\"Hotels emulator down\"}");
                    return;
                }
                sendJson(ex, 200, """
                        {
                          "simulate_unavailable": false,
                          "hotels": [
                            {
                              "id": 101,
                              "name": "Тест Плаза",
                              "address": "Шоссейная ул., 99",
                              "city": "Санкт-Петербург",
                              "airport_iata": "LED",
                              "total_rooms": 10,
                              "occupied_rooms": 2,
                              "free_rooms": 8,
                              "contact_phone": "+7 812 111-22-33",
                              "contact_email": "test@plaza.example",
                              "partner_name": "Test Plaza Group",
                              "active": true
                            }
                          ],
                          "bookings": [
                            {
                              "booking_id": "HTL-9001",
                              "hotel_id": 101,
                              "hotel_name": "Тест Плаза",
                              "passenger_name": "IVANOV IVAN",
                              "flight_number": "S71042",
                              "pnr": "PNR777",
                              "check_in": "2026-12-16",
                              "check_out": "2026-12-17",
                              "status": "booked"
                            }
                          ]
                        }
                        """);
            } else if ("POST".equals(method) && "/api/hotels/bookings".equals(path)) {
                int st = hotelPostStatus.get();
                if (st != 200) {
                    sendJson(ex, st, "{\"detail\":\"Hotel error " + st + "\"}");
                    return;
                }
                sendJson(ex, 200, """
                        {
                          "booking_id": "HTL-9001",
                          "hotel_id": "101",
                          "hotel_name": "Тест Плаза",
                          "address": "Шоссейная ул., 99",
                          "city": "Санкт-Петербург",
                          "check_in": "2026-12-16",
                          "check_out": "2026-12-17",
                          "status": "booked"
                        }
                        """);
            } else if ("POST".equals(method) && path.endsWith("/cancel")) {
                sendJson(ex, 200, "{\"status\":\"cancelled\"}");
            } else {
                sendJson(ex, 404, "{\"detail\":\"not found\"}");
            }
        });

        server.createContext("/api/transfers", ex -> {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            String reqBody = readBody(ex);
            recordedPaths.add(method + " " + path);
            recordedBodies.add(reqBody);

            if ("GET".equals(method) && "/api/transfers".equals(path)) {
                sendJson(ex, 200, """
                        {
                          "simulate_unavailable": false,
                          "transfers": [
                            {
                              "id": 201,
                              "airport_iata": "LED",
                              "direction": "to_hotel",
                              "departure_location": "Пулково, выход 3",
                              "arrival_location": "Тест Плаза",
                              "departure_time": "2026-12-16T12:30:00Z",
                              "vehicle_number": "Т999ТТ78",
                              "capacity": 12,
                              "assigned_count": 1,
                              "free_seats": 11,
                              "status": "scheduled"
                            }
                          ],
                          "assignments": [
                            {
                              "assignment_id": "TRF-8001",
                              "transfer_id": 201,
                              "vehicle_number": "Т999ТТ78",
                              "route": "Пулково, выход 3 → Тест Плаза",
                              "passenger_name": "IVANOV IVAN",
                              "flight_number": "S71042",
                              "pnr": "PNR777",
                              "status": "assigned"
                            }
                          ]
                        }
                        """);
            } else if ("POST".equals(method) && "/api/transfers/assignments".equals(path)) {
                int st = transferPostStatus.get();
                if (st != 200) {
                    sendJson(ex, st, "{\"detail\":\"Transfer error " + st + "\"}");
                    return;
                }
                sendJson(ex, 200, """
                        {
                          "assignment_id": "TRF-8001",
                          "transfer_id": "201",
                          "vehicle_number": "Т999ТТ78",
                          "departure_location": "Пулково, выход 3",
                          "arrival_location": "Тест Плаза",
                          "departure_time": "2026-12-16T12:30:00Z",
                          "direction": "to_hotel",
                          "status": "assigned"
                        }
                        """);
            } else if ("POST".equals(method) && path.endsWith("/cancel")) {
                sendJson(ex, 200, "{\"status\":\"cancelled\"}");
            } else {
                sendJson(ex, 404, "{\"detail\":\"not found\"}");
            }
        });

        server.createContext("/api/baggage", ex -> {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            String reqBody = readBody(ex);
            recordedPaths.add(method + " " + path);
            recordedBodies.add(reqBody);

            if ("GET".equals(method) && "/api/baggage/cells".equals(path)) {
                sendJson(ex, 200, """
                        {
                          "simulate_unavailable": false,
                          "cells": [
                            {
                              "id": 301,
                              "cell_number": "Z-99",
                              "airport_iata": "LED",
                              "location": "Пулково, терминал 1",
                              "max_weight_kg": 45.0,
                              "status": "occupied",
                              "occupant_name": "IVANOV IVAN",
                              "baggage_tag": "TAG-9901"
                            }
                          ],
                          "stored_items": [
                            {
                              "storage_id": "STR-7001",
                              "cell_id": 301,
                              "cell_number": "Z-99",
                              "location": "Пулково, терминал 1",
                              "baggage_tag": "TAG-9901",
                              "weight_kg": 18.0,
                              "baggage_type": "checked",
                              "passenger_name": "IVANOV IVAN",
                              "flight_number": "S71042",
                              "pnr": "PNR777",
                              "status": "stored",
                              "checked_in_at": "2026-12-16T11:15:00Z"
                            }
                          ]
                        }
                        """);
            } else if ("POST".equals(method) && "/api/baggage/store".equals(path)) {
                int st = baggagePostStatus.get();
                if (st != 200) {
                    sendJson(ex, st, "{\"detail\":\"Baggage error " + st + "\"}");
                    return;
                }
                sendJson(ex, 200, """
                        {
                          "storage_id": "STR-7001",
                          "cell_id": "301",
                          "cell_number": "Z-99",
                          "location": "Пулково, терминал 1",
                          "baggage_tag": "TAG-9901",
                          "status": "stored"
                        }
                        """);
            } else if ("POST".equals(method) && path.endsWith("/release")) {
                sendJson(ex, 200, "{\"status\":\"released\"}");
            } else {
                sendJson(ex, 404, "{\"detail\":\"not found\"}");
            }
        });

        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void liveBookingAndCancelWorkForAllThreePartners() throws Exception {
        PartnerEmulatorClient client = new HttpPartnerEmulatorClient(baseUrl, 2000, 3000, mapper);
        assertTrue(client.isEnabled());

        HotelProvisioner hotelProv = new HotelProvisioner(new InMemoryHotelRepository(), new InMemoryQuotaRepository(), client);
        TransferProvisioner transferProv = new TransferProvisioner(client);
        BaggageProvisioner baggageProv = new BaggageProvisioner(client);
        ProvisionerRegistry registry = new ProvisionerRegistry(List.of(hotelProv, transferProv, baggageProv));

        // 1. Hotel book + cancel
        Allocation hotelAlloc = registry.allocate(ServiceType.HOTEL, caze, flight, 1);
        assertFalse(hotelAlloc.manualRequired());
        assertEquals("Тест Плаза", hotelAlloc.providerName());
        assertEquals("HTL-9001", hotelAlloc.reference());
        assertEquals("REMOTE:HTL-9001", hotelAlloc.resourceRef());
        assertTrue(hotelAlloc.providerAddress().contains("Шоссейная ул., 99"));

        JsonNode hotelPayload = mapper.readTree(recordedBodies.get(0));
        assertEquals("LED", hotelPayload.get("airport_iata").asText());
        assertEquals("IVANOV IVAN", hotelPayload.get("passenger_name").asText());
        assertEquals("S71042", hotelPayload.get("flight_number").asText());
        assertEquals("PNR777", hotelPayload.get("pnr").asText());
        assertEquals("2026-12-16", hotelPayload.get("check_in").asText());
        assertEquals("2026-12-17", hotelPayload.get("check_out").asText());

        ServiceOrder hotelOrder = ServiceOrder.open(1, caze.id(), ServiceType.HOTEL,
                ReasonCode.FAP82_P99_HOTEL, hotelAlloc, LocalDateTime.now());
        registry.release(hotelOrder);
        assertTrue(recordedPaths.contains("POST /api/hotels/bookings/HTL-9001/cancel"));

        // 2. Transfer assign + cancel
        Allocation transferAlloc = registry.allocate(ServiceType.TRANSFER, caze, flight, 2);
        assertFalse(transferAlloc.manualRequired());
        assertEquals("Шаттл Т999ТТ78", transferAlloc.providerName());
        assertEquals("TRF-8001", transferAlloc.reference());
        assertEquals("REMOTE:TRF-8001", transferAlloc.resourceRef());
        assertEquals("Пулково, выход 3 → Тест Плаза", transferAlloc.providerAddress());

        ServiceOrder transferOrder = ServiceOrder.open(2, caze.id(), ServiceType.TRANSFER,
                ReasonCode.FAP82_P99_TRANSFER, transferAlloc, LocalDateTime.now());
        registry.release(transferOrder);
        assertTrue(recordedPaths.contains("POST /api/transfers/assignments/TRF-8001/cancel"));

        // 3. Baggage store + release
        Allocation baggageAlloc = registry.allocate(ServiceType.BAGGAGE, caze, flight, 3);
        assertFalse(baggageAlloc.manualRequired());
        assertEquals("Ячейка Z-99", baggageAlloc.providerName());
        assertEquals("Пулково, терминал 1", baggageAlloc.providerAddress());
        assertEquals("STR-7001", baggageAlloc.reference());
        assertEquals("REMOTE:STR-7001", baggageAlloc.resourceRef());
        assertTrue(baggageAlloc.note().contains("TAG-9901"));

        ServiceOrder baggageOrder = ServiceOrder.open(3, caze.id(), ServiceType.BAGGAGE,
                ReasonCode.FAP82_BAGGAGE, baggageAlloc, LocalDateTime.now());
        registry.release(baggageOrder);
        assertTrue(recordedPaths.contains("POST /api/baggage/store/STR-7001/release"));
    }

    @Test
    void returnsManualRequiredOn409NoCapacityAnd503Unavailable() {
        PartnerEmulatorClient client = new HttpPartnerEmulatorClient(baseUrl, 2000, 3000, mapper);
        HotelProvisioner hotelProv = new HotelProvisioner(new InMemoryHotelRepository(), new InMemoryQuotaRepository(), client);
        TransferProvisioner transferProv = new TransferProvisioner(client);
        BaggageProvisioner baggageProv = new BaggageProvisioner(client);

        // 409 -> manual_required with NO_QUOTA
        hotelPostStatus.set(409);
        transferPostStatus.set(409);
        baggagePostStatus.set(409);

        Allocation h409 = hotelProv.allocate(caze, flight, 1);
        assertTrue(h409.manualRequired());
        assertEquals(ReasonCode.NO_QUOTA, h409.reasonCode());

        Allocation t409 = transferProv.allocate(caze, flight, 2);
        assertTrue(t409.manualRequired());
        assertEquals(ReasonCode.NO_QUOTA, t409.reasonCode());

        Allocation b409 = baggageProv.allocate(caze, flight, 3);
        assertTrue(b409.manualRequired());
        assertEquals(ReasonCode.NO_QUOTA, b409.reasonCode());

        // 503 -> manual_required with PARTNER_UNAVAILABLE
        hotelPostStatus.set(503);
        transferPostStatus.set(503);
        baggagePostStatus.set(503);

        Allocation h503 = hotelProv.allocate(caze, flight, 4);
        assertTrue(h503.manualRequired());
        assertEquals(ReasonCode.PARTNER_UNAVAILABLE, h503.reasonCode());

        Allocation t503 = transferProv.allocate(caze, flight, 5);
        assertTrue(t503.manualRequired());
        assertEquals(ReasonCode.PARTNER_UNAVAILABLE, t503.reasonCode());

        Allocation b503 = baggageProv.allocate(caze, flight, 6);
        assertTrue(b503.manualRequired());
        assertEquals(ReasonCode.PARTNER_UNAVAILABLE, b503.reasonCode());
    }

    @Test
    void fetchesLiveCatalogForOperationsSnapshotAndHandlesPartialOutageGracefully() {
        PartnerEmulatorClient client = new HttpPartnerEmulatorClient(baseUrl, 2000, 3000, mapper);
        InMemoryOperationsRepository opsRepo = new InMemoryOperationsRepository(client);

        OperationsSnapshot snap = opsRepo.snapshot();
        assertEquals(1, snap.hotels().size());
        assertEquals("Тест Плаза", snap.hotels().get(0).name());
        assertEquals(8, snap.hotels().get(0).freeRooms());
        assertEquals(1, snap.hotelStays().size());
        assertEquals("IVANOV IVAN", snap.hotelStays().get(0).passengerName());

        assertEquals(1, snap.transfers().size());
        assertEquals("Т999ТТ78", snap.transfers().get(0).vehicleNumber());
        assertEquals(11, snap.transfers().get(0).freeSeats());
        assertEquals(1, snap.transferRides().size());

        assertEquals(1, snap.cells().size());
        assertEquals("Z-99", snap.cells().get(0).cellNumber());
        assertTrue(snap.cells().get(0).occupied());
        assertEquals(1, snap.baggageItems().size());
        assertEquals("TAG-9901", snap.baggageItems().get(0).baggageTag());

        // Partial outage: hotels returns 503, transfers & baggage still succeed without exception
        hotelsGetStatus.set(503);
        OperationsSnapshot degraded = opsRepo.snapshot();
        assertNotNull(degraded);
        assertTrue(degraded.hotels().isEmpty());
        assertEquals(1, degraded.transfers().size());
        assertEquals(1, degraded.cells().size());
    }

    @Test
    void blankUrlDisablesRemoteClientSafely() {
        PartnerEmulatorClient disabled = new HttpPartnerEmulatorClient("   ", 2000, 3000, mapper);
        assertFalse(disabled.isEnabled());
        assertTrue(disabled.fetchHotels().isEmpty());
        assertTrue(disabled.fetchTransfers().isEmpty());
        assertTrue(disabled.fetchBaggageCells().isEmpty());

        InMemoryOperationsRepository ops = new InMemoryOperationsRepository(disabled);
        OperationsSnapshot snap = ops.snapshot();
        assertTrue(snap.hotels().isEmpty());
        assertTrue(snap.transfers().isEmpty());
        assertTrue(snap.cells().isEmpty());
    }

    private static String readBody(HttpExchange ex) throws IOException {
        return new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
