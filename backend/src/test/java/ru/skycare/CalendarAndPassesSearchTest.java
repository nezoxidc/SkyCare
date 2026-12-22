package ru.skycare;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.skycare.common.time.MoscowTime;
import ru.skycare.dcs.domain.StoredCheckInPage;
import ru.skycare.dcs.infra.JdbcIngestRepository;
import ru.skycare.flight.domain.FlightCalendarDay;
import ru.skycare.flight.domain.FlightPage;
import ru.skycare.flight.domain.FlightSearchQuery;
import ru.skycare.flight.domain.FlightStatus;
import ru.skycare.flight.infra.JdbcFlightRepository;

/**
 * Интеграционные и JDBC-тесты 90-дневного календаря рейсов, постраничного поиска рейсов за пределами 48ч
 * и неограниченного серверного поиска посадочных талонов с заголовками X-Total-Count и X-Has-More.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"demo", "test"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CalendarAndPassesSearchTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Test
    void calendarAndPaginatedFlightsWorkBeyond48HoursWithHeadersAndCors() throws Exception {
        String airlineToken = login("airline", "skycare_airline");
        String adminToken = login("admin", "skycare_admin");
        String terminalToken = login("terminal", "demo");

        LocalDate today = MoscowTime.today();
        LocalDate day15 = today.plusDays(15);
        LocalDate day60 = today.plusDays(60);
        LocalDate day105 = today.plusDays(105);

        // Загружаем 3 рейса на day+15, 1 рейс на day+60 и 1 рейс на day+105 (все за пределами 48ч окна)
        String importJson = """
                {
                  "flights": [
                    {
                      "carrier": "S7", "flight_number": "S79101", "flight_date": "%s",
                      "origin": "DME", "destination": "OVB", "scheduled_departure": "%sT09:00:00"
                    },
                    {
                      "carrier": "S7", "flight_number": "S79102", "flight_date": "%s",
                      "origin": "DME", "destination": "LED", "scheduled_departure": "%sT12:00:00"
                    },
                    {
                      "carrier": "SU", "flight_number": "SU9103", "flight_date": "%s",
                      "origin": "SVO", "destination": "AER", "scheduled_departure": "%sT15:00:00"
                    },
                    {
                      "carrier": "S7", "flight_number": "S79201", "flight_date": "%s",
                      "origin": "DME", "destination": "KZN", "scheduled_departure": "%sT11:30:00"
                    },
                    {
                      "carrier": "S7", "flight_number": "S79301", "flight_date": "%s",
                      "origin": "DME", "destination": "SVX", "scheduled_departure": "%sT14:00:00"
                    }
                  ]
                }
                """.formatted(
                day15, day15, day15, day15, day15, day15,
                day60, day60, day105, day105);

        mvc.perform(post("/api/v1/flights/import")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(importJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imported_count", is(5)));

        // Получаем ID рейса SU9103 (на day+15 15:00) и вводим задержку до 18:00 — он должен подняться на 1-е место
        String lookupBody = mvc.perform(get("/api/v1/flights")
                        .param("date", day15.toString())
                        .param("q", "su9103")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(header().string("X-Has-More", "false"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].flight_number", is("SU9103")))
                .andReturn().getResponse().getContentAsString();
        String delayedFlightId = json.readTree(lookupBody).get(0).get("id").asText();

        mvc.perform(patch("/api/v1/flights/" + delayedFlightId + "/delay")
                        .header("Authorization", "Bearer " + airlineToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"actual_departure\":\"" + day15 + "T18:00:00\",\"source\":\"manual\",\"comment\":\"Погода\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("delayed")));

        // Доступ к календарю: terminal -> 403, без токена -> 401
        mvc.perform(get("/api/v1/flights/calendar"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/flights/calendar")
                        .header("Authorization", "Bearer " + terminalToken))
                .andExpect(status().isForbidden());

        // Календарь по умолчанию (90 дней) включает day+15 (3 рейса, 1 задержан) и day+60 (1 рейс, 0 задержан), но не day+105
        String cal90Body = mvc.perform(get("/api/v1/flights/calendar")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode cal90 = json.readTree(cal90Body);
        assertEquals(2, cal90.size());
        assertEquals(day15.toString(), cal90.get(0).get("date").asText());
        assertEquals(3, cal90.get(0).get("total_flights").asLong());
        assertEquals(1, cal90.get(0).get("delayed_flights").asLong());
        assertEquals(day60.toString(), cal90.get(1).get("date").asText());
        assertEquals(1, cal90.get(1).get("total_flights").asLong());
        assertEquals(0, cal90.get(1).get("delayed_flights").asLong());

        // При days=120 появляется и day+105
        String cal120Body = mvc.perform(get("/api/v1/flights/calendar")
                        .param("days", "120")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode cal120 = json.readTree(cal120Body);
        assertEquals(3, cal120.size());
        assertEquals(day105.toString(), cal120.get(2).get("date").asText());

        // Постраничный поиск на day+15 (page=0, size=2): сначала задержанный SU9103, затем самый ранний S79101
        mvc.perform(get("/api/v1/flights")
                        .param("date", day15.toString())
                        .param("page", "0")
                        .param("size", "2")
                        .header("Authorization", "Bearer " + airlineToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "3"))
                .andExpect(header().string("X-Has-More", "true"))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].flight_number", is("SU9103")))
                .andExpect(jsonPath("$[1].flight_number", is("S79101")));

        // Вторая страница (page=1, size=2): оставшийся S79102, X-Has-More=false
        mvc.perform(get("/api/v1/flights")
                        .param("date", day15.toString())
                        .param("page", "1")
                        .param("size", "2")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "3"))
                .andExpect(header().string("X-Has-More", "false"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].flight_number", is("S79102")));

        // Диапазон from_date / to_date и валидация обратного диапазона
        mvc.perform(get("/api/v1/flights")
                        .param("from_date", day15.toString())
                        .param("to_date", day60.toString())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "4"))
                .andExpect(header().string("X-Has-More", "false"))
                .andExpect(jsonPath("$", hasSize(4)));

        mvc.perform(get("/api/v1/flights")
                        .param("from_date", day60.toString())
                        .param("to_date", day15.toString())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());

        // Legacy GET /api/v1/flights без date/from_date/to_date/q/page/size сохраняет 48ч окно (не показывает day+15/60/105)
        mvc.perform(get("/api/v1/flights")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "0"))
                .andExpect(header().string("X-Has-More", "false"))
                .andExpect(jsonPath("$", hasSize(0)));

        // CORS экспортирует X-Total-Count и X-Has-More
        mvc.perform(get("/api/v1/flights")
                        .param("date", day15.toString())
                        .header("Origin", "http://localhost:8082")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Expose-Headers", containsString("X-Total-Count")))
                .andExpect(header().string("Access-Control-Expose-Headers", containsString("X-Has-More")));

        mvc.perform(options("/api/v1/flights")
                        .header("Origin", "http://localhost:8082")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk());
    }

    @Test
    void dcsCheckInsSupportsServerSideSearchAndPaginationWithHeaders() throws Exception {
        String adminToken = login("admin", "skycare_admin");
        LocalDate day20 = MoscowTime.today().plusDays(20);
        LocalDate day21 = MoscowTime.today().plusDays(21);

        // Загружаем 2 рейса
        String flightsJson = """
                {
                  "flights": [
                    {
                      "carrier": "S7", "flight_number": "S78801", "flight_date": "%s",
                      "origin": "DME", "destination": "OVB", "scheduled_departure": "%sT10:00:00"
                    },
                    {
                      "carrier": "SU", "flight_number": "SU8802", "flight_date": "%s",
                      "origin": "SVO", "destination": "LED", "scheduled_departure": "%sT14:00:00"
                    }
                  ]
                }
                """.formatted(day20, day20, day21, day21);
        mvc.perform(post("/api/v1/flights/import")
                        .header("X-Api-Key", "skycare-dcs-demo-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(flightsJson))
                .andExpect(status().isOk());

        // Ингестим 5 посадочных талонов с разными PNR, фамилиями, телефонами, местами, рейсами и датами
        String[][] paxRows = {
                {"EVT-SRCH-1", "S78801", day20.toString(), "VOLKOV", "ANTON", "PNR701", "01A", "+79991000001"},
                {"EVT-SRCH-2", "S78801", day20.toString(), "VOLKOVA", "MARIA", "PNR702", "02B", "+79991000002"},
                {"EVT-SRCH-3", "S78801", day20.toString(), "ORLOV", "DMITRY", "PNR703", "19F", "+79997778899"},
                {"EVT-SRCH-4", "SU8802", day21.toString(), "ZAYTSEV", "IVAN", "XYZ999", "07C", "+79992000004"},
                {"EVT-SRCH-5", "SU8802", day21.toString(), "BELOVA", "OLGA", "PNR705", "11D", "+79992000005"}
        };
        for (String[] r : paxRows) {
            String bc = String.format("M1%-20sE%-7sDMEOVBS7 8801 100Y%-4s0001 00", r[3] + "/" + r[4], r[5], r[6]);
            String payload = """
                    {
                      "event_id": "%s",
                      "flight_number": "%s",
                      "flight_date": "%s",
                      "passenger": {
                        "external_id": "%s",
                        "surname": "%s",
                        "given_name": "%s",
                        "birth_date": "1990-05-10",
                        "gender": "M",
                        "citizenship": "RU",
                        "document_type": "RU_PASSPORT",
                        "document_number": "4500%s",
                        "phone": "%s"
                      },
                      "pnr": "%s",
                      "seat": "%s",
                      "compartment": "Y",
                      "barcode": "%s",
                      "provider": "s7_dcs"
                    }
                    """.formatted(r[0], r[1], r[2], r[0], r[3], r[4], r[5], r[7], r[5], r[6], bc);
            mvc.perform(post("/api/v1/integrations/dcs/check-ins")
                            .header("X-Api-Key", "skycare-dcs-demo-key")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isOk());
        }

        // Пагинация без фильтра (limit=2, offset=0 и offset=4)
        mvc.perform(get("/api/v1/integrations/dcs/check-ins")
                        .param("offset", "0")
                        .param("limit", "2")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "5"))
                .andExpect(header().string("X-Has-More", "true"))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].pnr", is("PNR705")))
                .andExpect(jsonPath("$[1].pnr", is("XYZ999")));

        mvc.perform(get("/api/v1/integrations/dcs/check-ins")
                        .param("offset", "4")
                        .param("limit", "2")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "5"))
                .andExpect(header().string("X-Has-More", "false"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].pnr", is("PNR701")));

        // Поиск по фамилии (регистронезависимый) + пагинация внутри результатов
        mvc.perform(get("/api/v1/integrations/dcs/check-ins")
                        .param("q", "volkov")
                        .param("offset", "0")
                        .param("limit", "1")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "2"))
                .andExpect(header().string("X-Has-More", "true"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].surname", is("VOLKOVA")));

        // Поиск по PNR, телефону, месту, номеру рейса и дате вылета (включая доступ по X-Api-Key)
        mvc.perform(get("/api/v1/integrations/dcs/check-ins")
                        .param("q", "xyz999")
                        .header("X-Api-Key", "skycare-dcs-demo-key"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(header().string("X-Has-More", "false"))
                .andExpect(jsonPath("$[0].surname", is("ZAYTSEV")));

        mvc.perform(get("/api/v1/integrations/dcs/check-ins")
                        .param("q", "7778899")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(jsonPath("$[0].surname", is("ORLOV")));

        mvc.perform(get("/api/v1/integrations/dcs/check-ins")
                        .param("q", "19f")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(jsonPath("$[0].pnr", is("PNR703")));

        mvc.perform(get("/api/v1/integrations/dcs/check-ins")
                        .param("q", day21.toString())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "2"))
                .andExpect(header().string("X-Has-More", "false"))
                .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void jdbcFlightCalendarAndSearchBuildExpectedMoscowTimeSqlWithout48hCap() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Clock fixedMsk = Clock.fixed(Instant.parse("2026-12-21T12:00:00Z"), MoscowTime.ZONE);
        JdbcFlightRepository repo = new JdbcFlightRepository(jdbc, fixedMsk);

        List<String> executedSql = new ArrayList<>();
        List<Object[]> executedArgs = new ArrayList<>();

        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenAnswer(inv -> {
            executedSql.add(inv.getArgument(0, String.class));
            return 5L;
        });
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            executedSql.add(sql);
            Object[] args = new Object[inv.getArguments().length - 2];
            for (int i = 2; i < inv.getArguments().length; i++) {
                args[i - 2] = inv.getArgument(i);
            }
            executedArgs.add(args);
            if (sql.contains("GROUP BY day_date")) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getDate("day_date")).thenReturn(Date.valueOf(LocalDate.of(2027, 2, 10)));
                when(rs.getLong("total_flights")).thenReturn(100L);
                when(rs.getLong("delayed_flights")).thenReturn(4L);
                RowMapper<FlightCalendarDay> mapper = inv.getArgument(1, RowMapper.class);
                return List.of(mapper.mapRow(rs, 0));
            }
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(101L);
            when(rs.getString("carrier")).thenReturn("S7");
            when(rs.getString("flight_number")).thenReturn("S71042");
            when(rs.getString("origin")).thenReturn("DME");
            when(rs.getString("destination")).thenReturn("OVB");
            when(rs.getTimestamp("scheduled_msk")).thenReturn(Timestamp.valueOf(LocalDateTime.of(2027, 2, 10, 12, 0)));
            when(rs.getTimestamp("actual_msk")).thenReturn(null);
            when(rs.getString("delay_reason")).thenReturn(null);
            RowMapper<?> mapper = inv.getArgument(1, RowMapper.class);
            return List.of(mapper.mapRow(rs, 0));
        });

        List<FlightCalendarDay> cal = repo.calendar(90);
        assertEquals(1, cal.size());
        assertEquals(LocalDate.of(2027, 2, 10), cal.get(0).date());
        assertEquals(100L, cal.get(0).totalFlights());
        assertEquals(4L, cal.get(0).delayedFlights());
        assertEquals(OffsetDateTime.parse("2026-12-21T15:00:00+03:00"), executedArgs.get(0)[0]);
        assertEquals(OffsetDateTime.parse("2027-03-21T15:00:00+03:00"), executedArgs.get(0)[1]);
        assertTrue(executedSql.get(0).contains("GROUP BY day_date"));
        assertTrue(executedSql.get(0).contains("AT TIME ZONE 'Europe/Moscow'"));

        FlightPage page = repo.search(new FlightSearchQuery(
                LocalDate.of(2027, 2, 10), null, null, FlightStatus.SCHEDULED, "DME", "s7_10", 0, 2));
        assertEquals(5L, page.totalCount());
        assertTrue(page.hasMore());
        assertEquals(1, page.items().size());

        String countSql = executedSql.get(1);
        String selectSql = executedSql.get(2);
        assertTrue(countSql.startsWith("SELECT COUNT(*)"));
        assertTrue(selectSql.contains("LIMIT ? OFFSET ?"));
        assertFalse(selectSql.contains("<= ?\n"), "Extended search must not apply 48h upper cap");
        assertTrue(selectSql.contains("ESCAPE '\\'"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void jdbcIngestSearchQueriesAllPassesWithCountLimitOffsetAndDateText() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcIngestRepository repo = new JdbcIngestRepository(jdbc);

        List<String> executedSql = new ArrayList<>();
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenAnswer(inv -> {
            executedSql.add(inv.getArgument(0, String.class));
            return 42500L;
        });
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            executedSql.add(inv.getArgument(0, String.class));
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(500L);
            when(rs.getLong("flight_id")).thenReturn(12L);
            when(rs.getString("flight_number")).thenReturn("S71042");
            when(rs.getDate("flight_date")).thenReturn(Date.valueOf(LocalDate.of(2027, 1, 15)));
            when(rs.getString("origin")).thenReturn("DME");
            when(rs.getString("destination")).thenReturn("OVB");
            when(rs.getString("surname")).thenReturn("IVANOV");
            when(rs.getString("given_name")).thenReturn("IVAN");
            when(rs.getString("phone")).thenReturn("+79991112233");
            when(rs.getString("pnr")).thenReturn("PNR500");
            when(rs.getString("seat")).thenReturn("12A");
            when(rs.getString("barcode")).thenReturn("M1IVANOV/IVAN         EPNR500DMEOVBS7 1042 015Y012A0001 00");
            when(rs.getTimestamp("scanned_msk")).thenReturn(null);
            when(rs.getTimestamp("sched_msk")).thenReturn(Timestamp.valueOf(LocalDateTime.of(2027, 1, 15, 10, 0)));
            RowMapper<?> mapper = inv.getArgument(1, RowMapper.class);
            return List.of(mapper.mapRow(rs, 0));
        });

        StoredCheckInPage page = repo.searchCheckIns("ivanov", 50, 50);
        assertEquals(42500L, page.totalCount());
        assertTrue(page.hasMore());
        assertEquals(1, page.items().size());

        String countSql = executedSql.get(0);
        String selectSql = executedSql.get(1);
        assertTrue(countSql.contains("SELECT COUNT(*) FROM data.passes p JOIN data.flights f"));
        assertTrue(countSql.contains("(f.scheduled_departure AT TIME ZONE 'Europe/Moscow')::date::text"));
        assertTrue(selectSql.contains("ORDER BY p.id DESC"));
        assertTrue(selectSql.contains("LIMIT ? OFFSET ?"));
        assertFalse(selectSql.contains("event_id"));
        assertFalse(selectSql.contains("AT TIME ZONE 'UTC'"));
    }

    private String login(String user, String password) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + user + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("access_token").asText();
    }
}
