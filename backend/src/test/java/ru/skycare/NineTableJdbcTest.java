package ru.skycare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.skycare.caseflow.domain.CaseEvents.CaseCreated;
import ru.skycare.caseflow.domain.ServiceOrderEvents.Ctx;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceCancelled;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceCompleted;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceIssued;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceRedeemed;
import ru.skycare.caseflow.infra.JdbcCaseAuditListener;
import ru.skycare.common.ReasonCode;
import ru.skycare.dcs.domain.DcsPassenger;
import ru.skycare.dcs.domain.DcsProvider;
import ru.skycare.dcs.domain.IngestCheckIn;
import ru.skycare.dcs.domain.IngestPassenger;
import ru.skycare.dcs.domain.StoredCheckIn;
import ru.skycare.dcs.infra.JdbcIngestRepository;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.journal.infra.JdbcJournalRepository;
import ru.skycare.partner.client.application.PartnerEmulatorClient;
import ru.skycare.report.domain.OperationsSnapshot;
import ru.skycare.report.infra.JdbcOperationsRepository;
import ru.skycare.system.application.DatabaseHealthProbe;
import ru.skycare.system.infra.JdbcDatabaseHealthProbe;

/**
 * Юнит-тесты JDBC-слоя под 9-табличную схему PostgreSQL (без внешней БД, на Mockito JdbcTemplate).
 */
class NineTableJdbcTest {

    @Test
    void healthProbeChecksExactNineTables() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(9);

        JdbcDatabaseHealthProbe probe = new JdbcDatabaseHealthProbe(Optional.of(jdbc));
        DatabaseHealthProbe.Result ok = probe.check();
        assertTrue(ok.up());
        assertEquals("postgresql (9/9 tables)", ok.mode());

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sqlCaptor.capture(), eq(Integer.class));
        String sql = sqlCaptor.getValue();
        assertFalse(sql.contains("cells"));
        assertTrue(sql.contains("'hotels'"));
        assertTrue(sql.contains("'passes'"));

        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(8);
        DatabaseHealthProbe.Result mismatch = probe.check();
        assertFalse(mismatch.up());
        assertTrue(mismatch.mode().contains("8/9"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void ingestRepositoryInsertsWithoutEventIdColumnAndTracksDuplicatesInMemory() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(77L);
        when(rs.getLong("flight_id")).thenReturn(10L);
        when(rs.getString("flight_number")).thenReturn("S71055");
        when(rs.getDate("flight_date")).thenReturn(Date.valueOf(LocalDate.of(2026, 12, 8)));
        when(rs.getString("origin")).thenReturn("DME");
        when(rs.getString("destination")).thenReturn("OVB");
        when(rs.getString("surname")).thenReturn("IVANOV");
        when(rs.getString("given_name")).thenReturn("IVAN");
        when(rs.getString("phone")).thenReturn("+79991112233");
        when(rs.getString("pnr")).thenReturn("PNR001");
        when(rs.getString("seat")).thenReturn("12A");
        when(rs.getString("barcode")).thenReturn("M1IVANOV/IVAN         EPNR001DMEOVBS7 1055 342Y012A0001 00");
        when(rs.getTimestamp("scanned_msk")).thenReturn(null);
        when(rs.getTimestamp("sched_msk")).thenReturn(Timestamp.valueOf(LocalDateTime.of(2026, 12, 8, 12, 0)));

        List<String> executedSql = new ArrayList<>();
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            executedSql.add(sql);
            RowMapper<?> mapper = inv.getArgument(1, RowMapper.class);
            if (sql.contains("INSERT INTO data.passes")) {
                return List.of(77L);
            }
            return List.of(mapper.mapRow(rs, 0));
        });

        JdbcIngestRepository repo = new JdbcIngestRepository(jdbc);
        IngestPassenger pax = new IngestPassenger("P1", "IVANOV", "IVAN", null,
                LocalDate.of(1990, 1, 1), "M", "RU", "RU_PASSPORT", "4500112233", "+79991112233", null);
        IngestCheckIn checkIn = new IngestCheckIn("EVT-9T-001", "S71055", LocalDate.of(2026, 12, 8), pax,
                "PNR001", "12A", "Y", "0001", "M1IVANOV/IVAN         EPNR001DMEOVBS7 1055 342Y012A0001 00",
                DcsProvider.S7_DCS, LocalDateTime.of(2026, 12, 7, 18, 0));

        Optional<StoredCheckIn> first = repo.insertCheckInIfAbsent(10L, checkIn);
        assertTrue(first.isPresent());
        assertEquals("EVT-9T-001", first.get().eventId());

        // Same event_id is rejected as duplicate without even hitting DB
        Optional<StoredCheckIn> duplicate = repo.insertCheckInIfAbsent(10L, checkIn);
        assertTrue(duplicate.isEmpty());

        // Readback resolves tracked event_id without SQL event_id column
        List<StoredCheckIn> latest = repo.latestCheckIns(10);
        assertEquals(1, latest.size());
        assertEquals("EVT-9T-001", latest.get(0).eventId());

        for (String sql : executedSql) {
            assertFalse(sql.contains("event_id"), "SQL must not reference event_id: " + sql);
            assertFalse(sql.contains("hotel_id"), "SQL must not reference hotel_id: " + sql);
            assertFalse(sql.contains("transfer_id"), "SQL must not reference transfer_id: " + sql);
            assertFalse(sql.contains("AT TIME ZONE 'UTC'"), "SQL must use Europe/Moscow, not UTC: " + sql);
        }

        // Booking lookup queries data.passes JOIN data.flights with delayed-first ordering
        Optional<DcsPassenger> byBooking = repo.findCheckedInPassengerByBooking("pnr001", "ivanov");
        assertTrue(byBooking.isPresent());
        assertEquals("IVANOV", byBooking.get().surname());
        assertEquals("PNR001", byBooking.get().pnr());
        String bookingSql = executedSql.get(executedSql.size() - 1);
        assertTrue(bookingSql.contains("UPPER(TRIM(p.pnr)) = ?"));
        assertTrue(bookingSql.contains("UPPER(SPLIT_PART(TRIM(p.full_name), ' ', 1)) = ?"));
        assertTrue(bookingSql.contains("UPPER(SPLIT_PART(TRIM(p.full_name), '/', 1)) = ?"));
        assertTrue(bookingSql.contains("UPPER(TRIM(p.full_name)) = ?"));
        assertTrue(bookingSql.contains("ORDER BY (f.status = 'delayed') DESC, f.scheduled_departure DESC, p.id DESC"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void auditListenerInsertsServiceActsIntoHotelsTransfersBaggageAndUpdatesStatuses() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet passRs = mock(ResultSet.class);
        when(passRs.getLong("id")).thenReturn(501L);
        when(passRs.getLong("flight_id")).thenReturn(42L);
        when(passRs.getDate("flight_date")).thenReturn(Date.valueOf(LocalDate.of(2026, 12, 20)));
        when(passRs.getString("airport_iata")).thenReturn("DME");
        when(passRs.getString("airport_name")).thenReturn("Домодедово");
        when(passRs.getString("airport_city")).thenReturn("Москва");

        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1, RowMapper.class);
            return List.of(mapper.mapRow(passRs, 0));
        });

        List<String> insertSqls = new ArrayList<>();
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            insertSqls.add(sql);
            if (sql.contains("INSERT INTO dictionaries.hotels")) return 901L;
            if (sql.contains("INSERT INTO data.transfers")) return 902L;
            if (sql.contains("INSERT INTO data.baggage")) return 903L;
            return 0L;
        });

        JdbcCaseAuditListener listener = new JdbcCaseAuditListener(jdbc);

        listener.on(new CaseCreated("CASE-1", "FL-42", "S71055", "IVANOV", "PNR001"));
        verify(jdbc).update("UPDATE data.passes SET scanned_at = CURRENT_TIMESTAMP WHERE id = ?", 501L);

        Ctx hotelCtx = new Ctx("CASE-1", "SRV-0001", ServiceType.HOTEL, "FL-42", "S71055");
        Ctx transferCtx = new Ctx("CASE-1", "SRV-0002", ServiceType.TRANSFER, "FL-42", "S71055");
        Ctx baggageCtx = new Ctx("CASE-1", "SRV-0003", ServiceType.BAGGAGE, "FL-42", "S71055");

        listener.on(new ServiceIssued(hotelCtx, "terminal", "Аэро Плаза", "HTL-1"));
        listener.on(new ServiceIssued(transferCtx, "terminal", "Шаттл А777АА77", "TRF-1"));
        listener.on(new ServiceIssued(baggageCtx, "terminal", "Ячейка A-01", "STR-1"));

        assertEquals(3, insertSqls.size());
        assertTrue(insertSqls.get(0).contains("INSERT INTO dictionaries.hotels") && insertSqls.get(0).contains("pass_id"));
        assertTrue(insertSqls.get(1).contains("INSERT INTO data.transfers") && insertSqls.get(1).contains("pass_id"));
        assertTrue(insertSqls.get(2).contains("INSERT INTO data.baggage") && !insertSqls.get(2).contains("cell_id"));

        listener.on(new ServiceRedeemed(hotelCtx, "hotel", "desk"));
        listener.on(new ServiceRedeemed(transferCtx, "driver", "gate"));
        listener.on(new ServiceRedeemed(baggageCtx, "storage", "room"));
        verify(jdbc).update("UPDATE dictionaries.hotels SET hotel_status = 'checked_in' WHERE id = ?", 901L);
        verify(jdbc).update("UPDATE data.transfers SET transfer_status = 'boarded' WHERE id = ?", 902L);
        verify(jdbc).update(argThat(s -> s.contains("UPDATE data.baggage") && s.contains("storage_status = 'stored'")), eq(903L));

        listener.on(new ServiceCompleted(hotelCtx, "hotel"));
        listener.on(new ServiceCompleted(transferCtx, "driver"));
        listener.on(new ServiceCompleted(baggageCtx, "storage"));
        verify(jdbc).update("UPDATE dictionaries.hotels SET hotel_status = 'checked_out' WHERE id = ?", 901L);
        verify(jdbc).update("UPDATE data.transfers SET transfer_status = 'completed' WHERE id = ?", 902L);
        verify(jdbc).update(argThat(s -> s.contains("UPDATE data.baggage") && s.contains("storage_status = 'returned'")), eq(903L));

        listener.on(new ServiceCancelled(hotelCtx, "airline", ReasonCode.DELAY_REDUCED));
        listener.on(new ServiceCancelled(transferCtx, "airline", ReasonCode.DELAY_REDUCED));
        listener.on(new ServiceCancelled(baggageCtx, "airline", ReasonCode.DELAY_REDUCED));
        verify(jdbc).update("UPDATE dictionaries.hotels SET hotel_status = 'cancelled' WHERE id = ?", 901L);
        verify(jdbc).update("UPDATE data.transfers SET transfer_status = 'cancelled' WHERE id = ?", 902L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void operationsAndJournalNeverTouchRemovedTablesOrViewsAndHandleEmulator503() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<String> allSql = new ArrayList<>();

        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(inv -> {
            allSql.add(inv.getArgument(0, String.class));
            return List.of();
        });
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenAnswer(inv -> {
            allSql.add(inv.getArgument(0, String.class));
            return 0;
        });

        PartnerEmulatorClient failingClient = mock(PartnerEmulatorClient.class);
        when(failingClient.isEnabled()).thenReturn(true);
        when(failingClient.fetchHotels()).thenReturn(Optional.empty());
        when(failingClient.fetchTransfers()).thenReturn(Optional.empty());
        when(failingClient.fetchBaggageCells()).thenReturn(Optional.empty());

        JdbcOperationsRepository opsRepo = new JdbcOperationsRepository(jdbc, failingClient);
        OperationsSnapshot snap = opsRepo.snapshot();
        assertEquals(0, snap.scannedPassesTotal());
        assertTrue(snap.cells().isEmpty());

        // Must never write/upsert catalog rows into DB on snapshot()
        verify(jdbc, never()).update(anyString(), any(Object[].class));

        JdbcJournalRepository journalRepo = new JdbcJournalRepository(jdbc);
        assertTrue(journalRepo.find(null, null, 20).isEmpty());

        assertFalse(allSql.isEmpty());
        for (String sql : allSql) {
            assertFalse(sql.contains("dictionaries." + "cells"), "Must not query removed table: " + sql);
            assertFalse(sql.contains("v_hotel_" + "occupancy"), "Must not query removed view: " + sql);
            assertFalse(sql.contains("v_transfer_" + "occupancy"), "Must not query removed view: " + sql);
            assertFalse(sql.contains("cell_" + "id"), "Must not reference removed column: " + sql);
            assertFalse(sql.contains("p.hotel_" + "id"), "Must not reference removed pass column: " + sql);
            assertFalse(sql.contains("p.transfer_" + "id"), "Must not reference removed pass column: " + sql);
        }
    }
}
