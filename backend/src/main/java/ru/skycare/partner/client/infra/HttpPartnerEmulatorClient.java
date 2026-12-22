package ru.skycare.partner.client.infra;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.skycare.partner.client.application.PartnerCallResult;
import ru.skycare.partner.client.application.PartnerEmulatorClient;

/**
 * HTTP-клиент внешних эмуляторов партнёров (отели, трансферы, камера хранения) на базе java.net.http.HttpClient.
 * При пустом baseUrl полностью отключён, чтобы автономные тесты продолжали работать без сети.
 */
public class HttpPartnerEmulatorClient implements PartnerEmulatorClient {
    private static final Logger log = LoggerFactory.getLogger(HttpPartnerEmulatorClient.class);

    private final String baseUrl;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final Duration readTimeout;

    public HttpPartnerEmulatorClient(String baseUrl, int connectTimeoutMs, int readTimeoutMs, ObjectMapper mapper) {
        String trimmed = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.baseUrl = trimmed.isEmpty() ? null : trimmed;
        this.mapper = mapper;
        int connectMs = connectTimeoutMs > 0 ? connectTimeoutMs : 2000;
        int readMs = readTimeoutMs > 0 ? readTimeoutMs : 5000;
        this.readTimeout = Duration.ofMillis(readMs);
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectMs))
                .build();
    }

    @Override
    public boolean isEnabled() {
        return baseUrl != null;
    }

    // ------------------------------------------------------------------ Hotels

    @Override
    public PartnerCallResult<HotelBookingResponse> bookHotel(HotelBookingRequest req) {
        if (!isEnabled()) {
            return PartnerCallResult.unavailable("Partner client disabled");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("airport_iata", safe(req.airportIata()));
        body.put("passenger_name", safe(req.passengerName()));
        body.put("flight_number", safe(req.flightNumber()));
        body.put("pnr", safe(req.pnr()));
        body.put("check_in", safe(req.checkIn()));
        body.put("check_out", safe(req.checkOut()));

        return postForResult("/api/hotels/bookings", body, node -> new HotelBookingResponse(
                text(node, "booking_id"),
                text(node, "hotel_id"),
                text(node, "hotel_name"),
                text(node, "address"),
                text(node, "city"),
                text(node, "check_in"),
                text(node, "check_out"),
                text(node, "status")));
    }

    @Override
    public boolean cancelHotelBooking(String bookingId) {
        if (!isEnabled() || bookingId == null || bookingId.isBlank()) {
            return false;
        }
        return postCancel("/api/hotels/bookings/" + encodePath(bookingId) + "/cancel");
    }

    @Override
    public Optional<HotelsCatalog> fetchHotels() {
        if (!isEnabled()) {
            return Optional.empty();
        }
        return getJson("/api/hotels").flatMap(root -> {
            boolean unavailable = root.path("simulate_unavailable").asBoolean(false);
            if (unavailable) {
                log.warn("Hotels partner emulator reports simulate_unavailable=true");
                return Optional.empty();
            }
            List<RemoteHotel> hotels = new ArrayList<>();
            int idx = 1;
            for (JsonNode h : root.path("hotels")) {
                long id = parseLongId(h.get("id"), 1_000_000L + idx++);
                int total = h.path("total_rooms").asInt(0);
                int occupied = h.path("occupied_rooms").asInt(0);
                int free = h.has("free_rooms") ? h.path("free_rooms").asInt(Math.max(0, total - occupied))
                        : Math.max(0, total - occupied);
                hotels.add(new RemoteHotel(
                        id,
                        text(h, "id"),
                        text(h, "name"),
                        text(h, "address"),
                        text(h, "city"),
                        text(h, "airport_iata"),
                        total,
                        occupied,
                        free,
                        text(h, "contact_phone"),
                        text(h, "contact_email"),
                        text(h, "partner_name"),
                        h.path("active").asBoolean(true)));
            }
            List<RemoteHotelBooking> bookings = new ArrayList<>();
            for (JsonNode b : root.path("bookings")) {
                bookings.add(new RemoteHotelBooking(
                        text(b, "booking_id"),
                        parseLongId(b.get("hotel_id"), 0L),
                        text(b, "hotel_name"),
                        text(b, "passenger_name"),
                        text(b, "flight_number"),
                        text(b, "pnr"),
                        text(b, "check_in"),
                        text(b, "check_out"),
                        text(b, "status")));
            }
            return Optional.of(new HotelsCatalog(false, hotels, bookings));
        });
    }

    // ------------------------------------------------------------------ Transfers

    @Override
    public PartnerCallResult<TransferAssignmentResponse> assignTransfer(TransferAssignmentRequest req) {
        if (!isEnabled()) {
            return PartnerCallResult.unavailable("Partner client disabled");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("airport_iata", safe(req.airportIata()));
        body.put("direction", req.direction() == null || req.direction().isBlank() ? "to_hotel" : req.direction());
        body.put("passenger_name", safe(req.passengerName()));
        body.put("flight_number", safe(req.flightNumber()));
        body.put("pnr", safe(req.pnr()));

        return postForResult("/api/transfers/assignments", body, node -> new TransferAssignmentResponse(
                text(node, "assignment_id"),
                text(node, "transfer_id"),
                text(node, "vehicle_number"),
                text(node, "departure_location"),
                text(node, "arrival_location"),
                text(node, "departure_time"),
                text(node, "direction"),
                text(node, "status")));
    }

    @Override
    public boolean cancelTransferAssignment(String assignmentId) {
        if (!isEnabled() || assignmentId == null || assignmentId.isBlank()) {
            return false;
        }
        return postCancel("/api/transfers/assignments/" + encodePath(assignmentId) + "/cancel");
    }

    @Override
    public Optional<TransfersCatalog> fetchTransfers() {
        if (!isEnabled()) {
            return Optional.empty();
        }
        return getJson("/api/transfers").flatMap(root -> {
            boolean unavailable = root.path("simulate_unavailable").asBoolean(false);
            if (unavailable) {
                log.warn("Transfers partner emulator reports simulate_unavailable=true");
                return Optional.empty();
            }
            List<RemoteTransfer> transfers = new ArrayList<>();
            int idx = 1;
            for (JsonNode t : root.path("transfers")) {
                long id = parseLongId(t.get("id"), 2_000_000L + idx++);
                int capacity = t.path("capacity").asInt(18);
                int assigned = t.path("assigned_count").asInt(0);
                int freeSeats = t.has("free_seats") ? t.path("free_seats").asInt(Math.max(0, capacity - assigned))
                        : Math.max(0, capacity - assigned);
                transfers.add(new RemoteTransfer(
                        id,
                        text(t, "id"),
                        text(t, "airport_iata"),
                        text(t, "direction"),
                        text(t, "departure_location"),
                        text(t, "arrival_location"),
                        text(t, "departure_time"),
                        text(t, "vehicle_number"),
                        capacity,
                        assigned,
                        freeSeats,
                        text(t, "status")));
            }
            List<RemoteTransferAssignment> assignments = new ArrayList<>();
            for (JsonNode a : root.path("assignments")) {
                assignments.add(new RemoteTransferAssignment(
                        text(a, "assignment_id"),
                        parseLongId(a.get("transfer_id"), 0L),
                        text(a, "vehicle_number"),
                        text(a, "route"),
                        text(a, "passenger_name"),
                        text(a, "flight_number"),
                        text(a, "pnr"),
                        text(a, "status")));
            }
            return Optional.of(new TransfersCatalog(false, transfers, assignments));
        });
    }

    // ------------------------------------------------------------------ Baggage

    @Override
    public PartnerCallResult<BaggageStoreResponse> storeBaggage(BaggageStoreRequest req) {
        if (!isEnabled()) {
            return PartnerCallResult.unavailable("Partner client disabled");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("airport_iata", safe(req.airportIata()));
        body.put("passenger_name", safe(req.passengerName()));
        body.put("flight_number", safe(req.flightNumber()));
        body.put("pnr", safe(req.pnr()));
        body.put("weight_kg", req.weightKg() > 0 ? req.weightKg() : 18.0);
        body.put("baggage_type", req.baggageType() == null || req.baggageType().isBlank() ? "checked" : req.baggageType());

        return postForResult("/api/baggage/store", body, node -> new BaggageStoreResponse(
                text(node, "storage_id"),
                text(node, "cell_id"),
                text(node, "cell_number"),
                text(node, "location"),
                text(node, "baggage_tag"),
                text(node, "status")));
    }

    @Override
    public boolean releaseBaggage(String storageId) {
        if (!isEnabled() || storageId == null || storageId.isBlank()) {
            return false;
        }
        return postCancel("/api/baggage/store/" + encodePath(storageId) + "/release");
    }

    @Override
    public Optional<BaggageCatalog> fetchBaggageCells() {
        if (!isEnabled()) {
            return Optional.empty();
        }
        return getJson("/api/baggage/cells").flatMap(root -> {
            boolean unavailable = root.path("simulate_unavailable").asBoolean(false);
            if (unavailable) {
                log.warn("Baggage partner emulator reports simulate_unavailable=true");
                return Optional.empty();
            }
            List<RemoteBaggageCell> cells = new ArrayList<>();
            int idx = 1;
            for (JsonNode c : root.path("cells")) {
                long id = parseLongId(c.get("id"), 3_000_000L + idx++);
                cells.add(new RemoteBaggageCell(
                        id,
                        text(c, "id"),
                        text(c, "cell_number"),
                        text(c, "airport_iata"),
                        text(c, "location"),
                        c.path("max_weight_kg").asDouble(30.0),
                        text(c, "status"),
                        text(c, "occupant_name"),
                        text(c, "baggage_tag")));
            }
            List<RemoteStoredBaggage> stored = new ArrayList<>();
            for (JsonNode s : root.path("stored_items")) {
                stored.add(new RemoteStoredBaggage(
                        text(s, "storage_id"),
                        parseLongId(s.get("cell_id"), 0L),
                        text(s, "cell_number"),
                        text(s, "location"),
                        text(s, "baggage_tag"),
                        s.path("weight_kg").asDouble(18.0),
                        text(s, "baggage_type"),
                        text(s, "passenger_name"),
                        text(s, "flight_number"),
                        text(s, "pnr"),
                        text(s, "status"),
                        text(s, "checked_in_at")));
            }
            return Optional.of(new BaggageCatalog(false, cells, stored));
        });
    }

    // ------------------------------------------------------------------ HTTP helpers

    private <T> PartnerCallResult<T> postForResult(String path, Map<String, Object> payload,
                                                   Function<JsonNode, T> parser) {
        String url = baseUrl + path;
        try {
            String json = mapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(readTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = response.statusCode();
            if (code >= 200 && code < 300) {
                JsonNode root = mapper.readTree(response.body());
                return PartnerCallResult.ok(parser.apply(root));
            }
            String errMsg = extractDetail(response.body(), "HTTP " + code);
            if (code == 409) {
                log.info("Partner emulator {} reported no capacity (409): {}", url, errMsg);
                return PartnerCallResult.noCapacity(errMsg);
            }
            log.warn("Partner emulator {} returned HTTP {}: {}", url, code, errMsg);
            return PartnerCallResult.unavailable(errMsg);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            log.warn("Partner emulator call interrupted ({}): {}", url, ie.getMessage());
            return PartnerCallResult.unavailable("Interrupted");
        } catch (Exception ex) {
            log.warn("Partner emulator unavailable ({}): {}", url, ex.getMessage());
            return PartnerCallResult.unavailable(ex.getMessage());
        }
    }

    private boolean postCancel(String path) {
        String url = baseUrl + path;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(readTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return true;
            }
            log.warn("Partner emulator cancel {} returned HTTP {}", url, response.statusCode());
            return false;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            log.warn("Partner emulator cancel interrupted ({}): {}", url, ie.getMessage());
            return false;
        } catch (Exception ex) {
            log.warn("Partner emulator cancel failed ({}): {}", url, ex.getMessage());
            return false;
        }
    }

    private Optional<JsonNode> getJson(String path) {
        String url = baseUrl + path;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(readTimeout)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = response.statusCode();
            if (code >= 200 && code < 300) {
                return Optional.of(mapper.readTree(response.body()));
            }
            log.warn("Partner emulator GET {} returned HTTP {}", url, code);
            return Optional.empty();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            log.warn("Partner emulator GET interrupted ({}): {}", url, ie.getMessage());
            return Optional.empty();
        } catch (Exception ex) {
            log.warn("Partner emulator GET {} unavailable: {}", url, ex.getMessage());
            return Optional.empty();
        }
    }

    private String extractDetail(String body, String fallback) {
        if (body == null || body.isBlank()) {
            return fallback;
        }
        try {
            JsonNode root = mapper.readTree(body);
            if (root.hasNonNull("detail")) {
                return root.get("detail").asText();
            }
            if (root.hasNonNull("message")) {
                return root.get("message").asText();
            }
            if (root.hasNonNull("error")) {
                JsonNode err = root.get("error");
                return err.isTextual() ? err.asText() : err.path("message").asText(fallback);
            }
        } catch (Exception ignored) {
            // fallback below
        }
        return fallback;
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        return node.get(field).asText();
    }

    private static long parseLongId(JsonNode node, long fallback) {
        if (node == null || node.isNull()) {
            return fallback;
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        String raw = node.asText("").trim();
        if (raw.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ignored) {
            String digits = raw.replaceAll("\\D+", "");
            if (!digits.isEmpty()) {
                try {
                    return Long.parseLong(digits);
                } catch (NumberFormatException ignored2) {
                    // fallback below
                }
            }
            return fallback;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String encodePath(String segment) {
        return URLEncoder.encode(segment.trim(), StandardCharsets.UTF_8).replace("+", "%20");
    }
}
