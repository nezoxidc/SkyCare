package ru.skycare;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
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

        mvc.perform(get("/api/v1/health"))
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

        // Swagger UI и /v3/api-docs закрыты HTTP Basic Auth
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", containsString("Basic")));

        mvc.perform(get("/swagger-ui.html"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", containsString("Basic")));

        String wrongAuth = "Basic " + Base64.getEncoder().encodeToString("swagger:wrong".getBytes(StandardCharsets.UTF_8));
        mvc.perform(get("/v3/api-docs").header("Authorization", wrongAuth))
                .andExpect(status().isUnauthorized());

        String validAuth = "Basic " + Base64.getEncoder().encodeToString("swagger:skycare-docs-dev".getBytes(StandardCharsets.UTF_8));
        mvc.perform(get("/v3/api-docs").header("Authorization", validAuth))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Robots-Tag", containsString("noindex")))
                .andExpect(jsonPath("$.openapi").exists())
                .andExpect(jsonPath("$.info.title", is("SkyCare API")));

        mvc.perform(get("/api/v1/non-existent-route"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code", is("NOT_FOUND")));
    }

    @Test
    void fullHttpFlowWithDcsValidationWorks() throws Exception {
        String terminalToken = login("terminal");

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

        // Вход пассажира по коду брони (PNR) и фамилии (в нижнем регистре и с пробелами) -> открывает то же обращение
        mvc.perform(post("/api/v1/scan/booking")
                        .header("Authorization", "Bearer " + terminalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pnr\":\"  abc1234  \",\"last_name\":\"  ivanov  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(caseId)))
                .andExpect(jsonPath("$.passenger.surname", is("IVANOV")))
                .andExpect(jsonPath("$.passenger.pnr", is("ABC1234")))
                .andExpect(jsonPath("$.passenger.phone", is("+79161000001")));

        String neutralNotFound = "Бронирование не найдено — проверьте код брони (PNR) и фамилию";

        // Существующий PNR + НЕВЕРНАЯ фамилия -> единая нейтральная ошибка 404 PASSENGER_NOT_IN_DCS
        mvc.perform(post("/api/v1/scan/booking")
                        .header("Authorization", "Bearer " + terminalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pnr\":\"ABC1234\",\"last_name\":\"PETROV\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code", is("PASSENGER_NOT_IN_DCS")))
                .andExpect(jsonPath("$.error.message", is(neutralNotFound)));

        // Неизвестный PNR + любая фамилия -> та же самая нейтральная ошибка 404 PASSENGER_NOT_IN_DCS
        mvc.perform(post("/api/v1/scan/booking")
                        .header("Authorization", "Bearer " + terminalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pnr\":\"NOPE999\",\"last_name\":\"IVANOV\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code", is("PASSENGER_NOT_IN_DCS")))
                .andExpect(jsonPath("$.error.message", is(neutralNotFound)));

        // Слишком короткий PNR -> 400 BAD_REQUEST
        mvc.perform(post("/api/v1/scan/booking")
                        .header("Authorization", "Bearer " + terminalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pnr\":\"A1\",\"last_name\":\"IVANOV\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code", is("BAD_REQUEST")));
    }

    @Test
    void dcsUploadsFlightsAndOnlyAirlineStaffModifiesDelays() throws Exception {
        String airlineToken = login("airline", "skycare_airline");
        String adminToken = login("admin", "skycare_admin");
        String dcsToken = login("s7dcs");
        String terminalToken = login("terminal");

        // Старый пароль demo больше не работает для admin и airline -> 401 UNAUTHORIZED
        for (String staff : new String[]{"admin", "airline"}) {
            mvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"login\":\"" + staff + "\",\"password\":\"demo\"}"))
                    .andExpect(status().isUnauthorized());
        }

        // Лишние партнёрские учётные записи (hotel/driver/storage) отсутствуют -> 401 UNAUTHORIZED
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"hotel\",\"password\":\"demo\"}"))
                .andExpect(status().isUnauthorized());

        String flightPayload = """
                {
                  "carrier": "S7",
                  "flight_number": "S71055",
                  "flight_date": "2026-12-08",
                  "origin": "DME",
                  "destination": "OVB",
                  "scheduled_departure": "2026-12-08T11:30:00"
                }
                """;

        String importPayload = """
                {
                  "flights": [
                    {
                      "carrier": "S7",
                      "flight_number": "S71056",
                      "flight_date": "2026-12-08",
                      "origin": "DME",
                      "destination": "LED",
                      "scheduled_departure": "2026-12-08T13:00:00"
                    }
                  ]
                }
                """;

        // airline_staff, admin и terminal НЕ могут загружать или импортировать рейсы -> 403 FORBIDDEN
        for (String tok : new String[]{airlineToken, adminToken, terminalToken}) {
            mvc.perform(post("/api/v1/flights")
                            .header("Authorization", "Bearer " + tok)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(flightPayload))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code", is("FORBIDDEN")));

            mvc.perform(post("/api/v1/flights/import")
                            .header("Authorization", "Bearer " + tok)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(importPayload))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code", is("FORBIDDEN")));
        }

        // Без авторизации или с неверным X-Api-Key -> 401 UNAUTHORIZED
        mvc.perform(post("/api/v1/flights")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(flightPayload))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/flights")
                        .header("X-Api-Key", "wrong-api-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(flightPayload))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/flights/import")
                        .header("X-Api-Key", "wrong-api-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(importPayload))
                .andExpect(status().isUnauthorized());

        // Дублирующий DCS-эндпоинт рейсов отсутствует -> 404
        mvc.perform(post("/api/v1/integrations/dcs/flights")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(flightPayload))
                .andExpect(status().isNotFound());

        String checkInPayload = """
                {
                  "event_id": "EVT-SMOKE-001",
                  "flight_number": "S71055",
                  "flight_date": "2026-12-08",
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

        // Пока DCS не загрузил рейс, DCS-регистрация -> 404 FLIGHT_NOT_FOUND
        mvc.perform(post("/api/v1/integrations/dcs/check-ins")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(checkInPayload))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code", is("FLIGHT_NOT_FOUND")));

        // DCS по X-Api-Key загружает рейс -> 200 OK
        String createdBody = mvc.perform(post("/api/v1/flights")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(flightPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flight_number", is("S71055")))
                .andReturn().getResponse().getContentAsString();
        String createdId = json.readTree(createdBody).get("id").asText();

        // DCS по Bearer (s7dcs) и по X-Api-Key может импортировать расписание -> 200 OK
        mvc.perform(post("/api/v1/flights/import")
                        .header("Authorization", "Bearer " + dcsToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(importPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imported_count", is(1)))
                .andExpect(jsonPath("$.imported_by", is("s7dcs")));

        mvc.perform(post("/api/v1/flights/import")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(importPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imported_count", is(1)))
                .andExpect(jsonPath("$.imported_by", is("dcs")));

        // Просмотр рейсов доступен airline_staff и admin
        for (String tok : new String[]{airlineToken, adminToken}) {
            mvc.perform(get("/api/v1/flights")
                            .header("Authorization", "Bearer " + tok))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/v1/flights/" + createdId)
                            .header("Authorization", "Bearer " + tok))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.flight_number", is("S71055")));
        }

        // Только airline_staff может менять задержку; admin, s7dcs, terminal -> 403, X-Api-Key -> 401
        String delayPayload = "{\"actual_departure\":\"2026-12-08T20:00:00\",\"source\":\"manual\",\"comment\":\"Погодные условия\"}";
        for (String tok : new String[]{adminToken, dcsToken, terminalToken}) {
            mvc.perform(patch("/api/v1/flights/" + createdId + "/delay")
                            .header("Authorization", "Bearer " + tok)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(delayPayload))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code", is("FORBIDDEN")));
        }

        mvc.perform(patch("/api/v1/flights/" + createdId + "/delay")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delayPayload))
                .andExpect(status().isUnauthorized());

        mvc.perform(patch("/api/v1/flights/" + createdId + "/delay")
                        .header("Authorization", "Bearer " + airlineToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delayPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delay_minutes", is(510)));

        // Теперь DCS-регистрация на загруженный рейс -> 200 OK
        mvc.perform(post("/api/v1/integrations/dcs/check-ins")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(checkInPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.event_id", is("EVT-SMOKE-001")))
                .andExpect(jsonPath("$.flight_number", is("S71055")))
                .andExpect(jsonPath("$.surname", is("SMIRNOVA")))
                .andExpect(jsonPath("$.full_name", is("SMIRNOVA ELENA")));

        // Повторная отправка того же события -> 409 DUPLICATE_CHECK_IN
        mvc.perform(post("/api/v1/integrations/dcs/check-ins")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(checkInPayload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code", is("DUPLICATE_CHECK_IN")));

        mvc.perform(get("/api/v1/integrations/dcs/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.check_ins_count", is(1)))
                .andExpect(jsonPath("$.duplicates_rejected", is(1)));

        // Чтение последних регистраций работает по Bearer (admin, airline_staff, passenger_terminal) без X-Api-Key
        for (String tok : new String[]{adminToken, airlineToken, terminalToken}) {
            mvc.perform(get("/api/v1/integrations/dcs/check-ins")
                            .header("Authorization", "Bearer " + tok))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].event_id", is("EVT-SMOKE-001")));
        }

        // Операционная сводка (9-табличная схема) и журнал доступны admin и airline_staff
        mvc.perform(get("/api/v1/reports/operations")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hotels").isArray())
                .andExpect(jsonPath("$.hotel_stays").isArray())
                .andExpect(jsonPath("$.transfers").isArray())
                .andExpect(jsonPath("$.transfer_rides").isArray())
                .andExpect(jsonPath("$.cells").isArray())
                .andExpect(jsonPath("$.baggage_items").isArray())
                .andExpect(jsonPath("$.scanned_passes_total", is(0)));

        mvc.perform(get("/api/v1/journal")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }

    private String login(String user) throws Exception {
        return login(user, "demo");
    }

    private String login(String user, String password) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + user + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type", is("bearer")))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("access_token").asText();
    }
}
