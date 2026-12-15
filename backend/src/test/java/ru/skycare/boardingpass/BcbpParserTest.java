package ru.skycare.boardingpass;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import ru.skycare.TestBarcodes;
import ru.skycare.boardingpass.domain.BoardingPass;
import ru.skycare.boardingpass.infra.BcbpParser;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

class BcbpParserTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 20);
    private final BcbpParser parser = new BcbpParser();

    @Test
    void parsesContractSample() {
        BoardingPass bp = parser.parse(TestBarcodes.CONTRACT_SAMPLE, TODAY);
        assertEquals("IVANOV", bp.surname());
        assertEquals("IVAN", bp.givenName());
        assertEquals("ABC1234", bp.pnr());
        assertEquals("LED", bp.origin());
        assertEquals("SVO", bp.destination());
        assertEquals("SU", bp.carrier());
        assertEquals("SU1234", bp.flightNumber());
        assertEquals(LocalDate.of(2026, 10, 20), bp.flightDate());
        assertEquals("12A", bp.seat());
        assertEquals("Y", bp.compartment());
        assertEquals("1", bp.sequenceNumber());
    }

    @Test
    void parsesStandard60CharBarcode() {
        String code = TestBarcodes.standard("PETROVA/ANNA", "XYZ9876", "SVO", "LED", "SU", "1500", 293, "004C");
        assertEquals(60, code.length());
        BoardingPass bp = parser.parse(code, TODAY);
        assertEquals("PETROVA", bp.surname());
        assertEquals("ANNA", bp.givenName());
        assertEquals("SU1500", bp.flightNumber());
        assertEquals("4C", bp.seat());
        assertEquals(LocalDate.of(2026, 10, 20), bp.flightDate());
    }

    @Test
    void picksYearClosestToToday() {
        // день 5 (5 января) при «сегодня» 28 декабря 2026 — это январь следующего года
        String code = TestBarcodes.standard("A/B", "AAA1111", "LED", "SVO", "SU", "1234", 5, "001A");
        assertEquals(LocalDate.of(2027, 1, 5), parser.parse(code, LocalDate.of(2026, 12, 28)).flightDate());
    }

    @Test
    void parsesPhoneEmbeddedInBoardingPass() {
        String code = TestBarcodes.standard("SMIRNOV/ARTEM", "XYZ1234", "DME", "OVB", "S7", "1001", 293, "012A")
                + " TEL:+79161234567";
        BoardingPass bp = parser.parse(code, TODAY);
        assertEquals("SMIRNOV", bp.surname());
        assertEquals("ARTEM", bp.givenName());
        assertEquals("S71001", bp.flightNumber());
        assertEquals("+79161234567", bp.phone());

        String plain = TestBarcodes.standard("PETROVA/ANNA", "XYZ9876", "SVO", "LED", "SU", "1500", 293, "004C");
        assertEquals(null, parser.parse(plain, TODAY).phone());
    }

    @Test
    void rejectsGarbage() {
        AppException e = assertThrows(AppException.class, () -> parser.parse("hello", TODAY));
        assertEquals(ErrorCode.BCBP_INVALID, e.code());
        assertEquals(422, e.code().httpStatus());
        assertThrows(AppException.class, () -> parser.parse(null, TODAY));
    }
}
