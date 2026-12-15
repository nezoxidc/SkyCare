package ru.skycare;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Сквозная проверка под настоящим Spring Boot: контекст, JSON snake_case, валидация,
 * CORS, DCS-ингест (с дублем 409), обработка 404 и генерация OpenAPI (/v3/api-docs).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"demo", "test"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SpringContextSmokeTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Test
    void contextStartsHealthRulesCorsAndOpenApiWork() throws Exception {
        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ok")));

        mvc.perform(get("/api/v1/rules"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version", is("fap82-p99-v1")))
                .andExpect(jsonPath("$.hotel_day_minutes", is(480)))
                .andExpect(jsonPath("$.hotel_night_minutes", is(360)));

        mvc.perform(options("/api/v1/auth/login")
                        .header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"));

        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").exists())
                .andExpect(jsonPath("$.info.title", is("SkyCare API")));

        mvc.perform(get("/api/v1/non-existent-route"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code", is("NOT_FOUND")));
    }

    @Test
    void fullHttpFlowWithDcsValidationWorks() throws Exception {
        String terminalToken = login("terminal");
        String airlineToken = login("airline");

        // Манифест DCS доступен сотруднику авиакомпании
        mvc.perform(get("/api/v1/dcs/flights/SU1234/manifest")
                        .param("date", "2026-10-20")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(3))))
                .andExpect(jsonPath("$[0].provider", is("astra_dcs")));

        // Поддельный посадочный (пассажира нет в DCS) -> 404 PASSENGER_NOT_IN_DCS
        String forged = TestBarcodes.onSu1234("FORGED/USER", "NOPE999", "022F");
        mvc.perform(post("/api/v1/scan")
                        .header("Authorization", "Bearer " + terminalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\"" + forged + "\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code", is("PASSENGER_NOT_IN_DCS")));

        // Реальный демо-посадочный из DCS -> 200 OK, поля в snake_case, enum в нижнем регистре
        String scanBody = mvc.perform(post("/api/v1/scan")
                        .header("Authorization", "Bearer " + terminalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\"" + TestBarcodes.CONTRACT_SAMPLE + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.day_part", is("day")))
                .andExpect(jsonPath("$.wait_minutes", is(520)))
                .andExpect(jsonPath("$.entitlements[0].service_type", is("hotel")))
                .andExpect(jsonPath("$.entitlements[0].entitled", is(true)))
                .andReturn().getResponse().getContentAsString();

        JsonNode scanned = json.readTree(scanBody);
        String caseId = scanned.get("id").asText();
        String caseToken = scanned.get("case_token").asText();

        // Выдача всех услуг по case_token
        mvc.perform(post("/api/v1/cases/" + caseId + "/services/issue-all")
                        .header("Authorization", "Bearer " + caseToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.services", hasSize(3)))
                .andExpect(jsonPath("$.services[0].status", is("issued")));

        // Проверка пустого тела -> 400 BAD_REQUEST с полями валидации
        mvc.perform(post("/api/v1/scan")
                        .header("Authorization", "Bearer " + terminalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code", is("BAD_REQUEST")))
                .andExpect(jsonPath("$.error.details.barcode", containsString("")));
    }

    @Test
    void dcsIngestEndpointValidatesSavesAndRejectsDuplicates() throws Exception {
        String payload = """
                {
                  "event_id": "EVT-SMOKE-001",
                  "flight_number": "S71055",
                  "flight_date": "2026-12-08",
                  "flight": {
                    "flight_number": "S71055",
                    "carrier": "S7",
                    "flight_date": "2026-12-08",
                    "origin": "DME",
                    "destination": "OVB",
                    "scheduled_departure": "2026-12-08T11:30:00",
                    "aircraft_type": "A320neo",
                    "capacity": 180,
                    "status": "scheduled"
                  },
                  "passenger": {
                    "external_id": "PAX-SMOKE-1",
                    "surname": "SMIRNOVA",
                    "given_name": "ELENA",
                    "patronymic": "IGOREVNA",
                    "birth_date": "1991-04-12",
                    "gender": "F",
                    "citizenship": "RU",
                    "document_type": "RU_PASSPORT",
                    "document_number": "4519887766",
                    "phone": "+79991112233",
                    "email": "elena@example.test"
                  },
                  "pnr": "S7TEST1",
                  "seat": "14A",
                  "compartment": "Y",
                  "sequence_number": "0012",
                  "barcode": "M1SMIRNOVA/ELENA      ES7TEST1DMEOVBS7 1055 342Y014A0012 00",
                  "provider": "s7_dcs",
                  "checked_in_at": "2026-12-07T18:00:00"
                }
                """;

        mvc.perform(post("/api/v1/integrations/dcs/check-ins")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.event_id", is("EVT-SMOKE-001")))
                .andExpect(jsonPath("$.flight_number", is("S71055")))
                .andExpect(jsonPath("$.surname", is("SMIRNOVA")));

        // Повторная отправка того же события -> 409 DUPLICATE_CHECK_IN
        mvc.perform(post("/api/v1/integrations/dcs/check-ins")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code", is("DUPLICATE_CHECK_IN")));

        mvc.perform(get("/api/v1/integrations/dcs/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.check_ins_count", is(1)))
                .andExpect(jsonPath("$.duplicates_rejected", is(1)));
    }

    private String login(String user) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + user + "\",\"password\":\"demo\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type", is("bearer")))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("access_token").asText();
    }
}
