package ru.skycare;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"demo", "test"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AdminAndPassengersTest {

    private static final byte[] FAKE_PNG = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
    private static HttpServer barcodeServer;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) throws IOException {
        barcodeServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        barcodeServer.createContext("/api/barcodes/render", ex -> {
            String query = ex.getRequestURI().getQuery();
            if (query != null && query.contains("format=pdf417")) {
                ex.getResponseHeaders().add("Content-Type", "image/png");
                ex.sendResponseHeaders(200, FAKE_PNG.length);
                ex.getResponseBody().write(FAKE_PNG);
            } else {
                ex.sendResponseHeaders(500, 0);
            }
            ex.close();
        });
        barcodeServer.start();
        registry.add("skycare.barcodes.base-url", () -> "http://127.0.0.1:" + barcodeServer.getAddress().getPort());
    }

    @AfterAll
    static void stopServer() {
        if (barcodeServer != null) {
            barcodeServer.stop(0);
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Test
    void emulatorGateSessionVerifyAndLogoutFlow() throws Exception {
        String adminToken = login("admin", "skycare_admin");
        String airlineToken = login("airline", "skycare_airline");

        // Unauthenticated & non-admin blocked
        mvc.perform(get("/api/v1/admin/emulators/verify"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/admin/emulators/verify")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/admin/emulators/session")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isForbidden());

        // Verify works directly with admin Bearer token
        mvc.perform(get("/api/v1/admin/emulators/verify")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        // Create cookie session
        MvcResult createRes = mvc.perform(post("/api/v1/admin/emulators/session")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url", is("/emulators-gate/")))
                .andExpect(jsonPath("$.expires_in_seconds", is(14400)))
                .andExpect(header().string("Set-Cookie", containsString("skycare_emu_session=")))
                .andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
                .andExpect(header().string("Set-Cookie", containsString("SameSite=Lax")))
                .andExpect(header().string("Set-Cookie", containsString("Path=/;")))
                .andReturn();

        String setCookie = createRes.getResponse().getHeader("Set-Cookie");
        String sessionId = extractCookieValue(setCookie, "skycare_emu_session");
        Cookie sessionCookie = new Cookie("skycare_emu_session", sessionId);

        // Verify works with cookie
        mvc.perform(get("/api/v1/admin/emulators/verify").cookie(sessionCookie))
                .andExpect(status().isOk());

        // Logout invalidates session and expires cookie
        mvc.perform(post("/api/v1/admin/emulators/logout").cookie(sessionCookie))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString("Path=/;")))
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));

        mvc.perform(get("/api/v1/admin/emulators/verify").cookie(sessionCookie))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void notificationChannelsEndpointReturnsRegisteredChannelsForAdminOnly() throws Exception {
        String adminToken = login("admin", "skycare_admin");
        String airlineToken = login("airline", "skycare_airline");

        mvc.perform(get("/api/v1/admin/notifications/channels")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/admin/notifications/channels")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(4)))
                .andExpect(jsonPath("$[*].name", hasItem("sms")))
                .andExpect(jsonPath("$[*].name", hasItem("telegram")))
                .andExpect(jsonPath("$[*].name", hasItem("max")))
                .andExpect(jsonPath("$[*].name", hasItem("webhook")));
    }

    @Test
    void barcodeProxyValidatesAuthAndParamsAndReturnsPng() throws Exception {
        String adminToken = login("admin", "skycare_admin");
        String airlineToken = login("airline", "skycare_airline");

        // Auth checks
        mvc.perform(get("/api/v1/admin/barcodes/render?format=pdf417&data=M1TEST"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/admin/barcodes/render?format=pdf417&data=M1TEST")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isForbidden());

        // Input validation
        mvc.perform(get("/api/v1/admin/barcodes/render?format=ean13&data=12345")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/admin/barcodes/render?format=pdf417&data=   ")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        String tooLong = "A".repeat(1025);
        mvc.perform(get("/api/v1/admin/barcodes/render")
                        .param("format", "pdf417")
                        .param("data", tooLong)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());

        // Valid proxy via admin Bearer
        MvcResult pngRes = mvc.perform(get("/api/v1/admin/barcodes/render")
                        .param("format", "pdf417")
                        .param("data", "M1IVANOV/IVAN")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn();
        assertArrayEquals(FAKE_PNG, pngRes.getResponse().getContentAsByteArray());

        // Valid proxy via emulator cookie
        MvcResult sessionRes = mvc.perform(post("/api/v1/admin/emulators/session")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        String sid = extractCookieValue(sessionRes.getResponse().getHeader("Set-Cookie"), "skycare_emu_session");
        mvc.perform(get("/api/v1/admin/barcodes/render")
                        .param("format", "pdf417")
                        .param("data", "M1COOKIE/TEST")
                        .cookie(new Cookie("skycare_emu_session", sid)))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG));

        // Upstream failure -> 503 SERVICE_UNAVAILABLE
        mvc.perform(get("/api/v1/admin/barcodes/render")
                        .param("format", "qr")
                        .param("data", "M1FAIL")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void flightPassengersEndpointReturnsSortedListWithCaseEnrichment() throws Exception {
        String airlineToken = login("airline", "skycare_airline");
        String terminalToken = login("terminal", "demo");

        // Terminal role forbidden
        mvc.perform(get("/api/v1/flights/FL-1001/passengers")
                        .header("Authorization", "Bearer " + terminalToken))
                .andExpect(status().isForbidden());

        // Unknown flight -> 404 FLIGHT_NOT_FOUND
        mvc.perform(get("/api/v1/flights/FL-UNKNOWN/passengers")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code", is("FLIGHT_NOT_FOUND")));

        // Open a case for IVANOV on SU1234 (FL-1001)
        String scanBody = mvc.perform(post("/api/v1/scan")
                        .header("Authorization", "Bearer " + terminalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\"" + TestBarcodes.CONTRACT_SAMPLE + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String caseId = json.readTree(scanBody).get("id").asText();

        String paxBody = mvc.perform(get("/api/v1/flights/FL-1001/passengers")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].seat", is("12A")))
                .andExpect(jsonPath("$[0].surname", is("IVANOV")))
                .andExpect(jsonPath("$[0].full_name", is("IVANOV IVAN")))
                .andExpect(jsonPath("$[0].case_id", is(caseId)))
                .andExpect(jsonPath("$[0].case_status", is("active")))
                .andExpect(jsonPath("$[1].seat", is("13B")))
                .andExpect(jsonPath("$[2].seat", is("14C")))
                .andReturn().getResponse().getContentAsString();

        JsonNode arr = json.readTree(paxBody);
        List<String> expectedFields = List.of(
                "full_name", "surname", "given_name", "pnr", "seat", "phone",
                "barcode", "checked_in_at", "case_id", "case_status");
        for (String field : expectedFields) {
            if (!arr.get(0).has(field)) {
                throw new AssertionError("Missing field: " + field + " in " + arr.get(0));
            }
        }
    }

    private String login(String user, String password) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + user + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("access_token").asText();
    }

    private static String extractCookieValue(String setCookieHeader, String name) {
        String prefix = name + "=";
        int start = setCookieHeader.indexOf(prefix);
        int valueStart = start + prefix.length();
        int end = setCookieHeader.indexOf(';', valueStart);
        return end < 0 ? setCookieHeader.substring(valueStart) : setCookieHeader.substring(valueStart, end);
    }
}
