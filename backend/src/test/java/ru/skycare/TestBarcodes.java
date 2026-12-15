package ru.skycare;

/** Штрихкоды для тестов. */
public final class TestBarcodes {
    private TestBarcodes() {}

    /** Образец из API.md (57 символов) — разбирается запасным разбором. */
    public static final String CONTRACT_SAMPLE = "M1IVANOV/IVAN       EABC1234LEDSVOSU 1234 293Y012A0001 00";

    /** Настоящие 60 символов по стандарту IATA 792. */
    public static String standard(String name, String pnr, String from, String to, String carrier, String flight,
                                  int julianDay, String seat) {
        return String.format("M1%-20sE%-7s%s%s%-3s%-5s%03dY%-4s%-5s%s%s",
                name, pnr, from, to, carrier, flight, julianDay, seat, "0001", "0", "00");
    }

    /** Пассажир на рейсе SU1234 (FL-1001) с заданными PNR и местом. */
    public static String onSu1234(String name, String pnr, String seat) {
        return standard(name, pnr, "LED", "SVO", "SU", "1234", 293, seat);
    }
}
