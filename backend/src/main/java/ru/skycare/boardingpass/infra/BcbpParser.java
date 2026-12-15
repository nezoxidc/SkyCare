package ru.skycare.boardingpass.infra;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import ru.skycare.boardingpass.application.BoardingPassParser;
import ru.skycare.boardingpass.domain.BoardingPass;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

/**
 * Разбор штрихкода IATA Resolution 792, формат M, обязательная часть 60 символов
 * + опциональная условная часть с телефоном пассажира (например, {@code TEL:+79161234567}).
 *
 * <p>Раскладка (позиции с нуля): 0 формат, 1 число сегментов, 2–21 имя (20), 22 индикатор e-ticket,
 * 23–29 PNR, 30–32 откуда, 33–35 куда, 36–38 перевозчик, 39–43 номер рейса, 44–46 день года,
 * 47 класс, 48–51 место, 52–56 порядковый номер, 57 статус, 58–59 длина условной части.
 */
@Component
public class BcbpParser implements BoardingPassParser {

    private static final Pattern LENIENT = Pattern.compile(
            "^M(\\d)(.+?) *([E ])([A-Z0-9]{6}[A-Z0-9 ])([A-Z]{3})([A-Z]{3})([A-Z0-9]{2}) ?"
                    + "(\\d{1,4}[A-Z]?) *(\\d{3})([A-Z])(\\d{3}[A-Z])(\\d{4}) ?.*$");

    private static final Pattern PHONE_TAG = Pattern.compile("(?:TEL|PHONE|PH):\\s*(\\+?\\d[\\d\\-]{6,18}\\d)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_PHONE = Pattern.compile("(\\+\\d{7,15})\\s*$");

    @Override
    public BoardingPass parse(String barcode, LocalDate today) {
        if (barcode == null || barcode.length() < 30 || barcode.charAt(0) != 'M') {
            throw invalid("ожидается формат M");
        }
        String phone = extractPhone(barcode);
        String core = stripPhoneSuffix(barcode);

        String name, pnr, from, to, carrier, flightNo, julian, compartment, seat, seq;
        if (core.length() >= 60) {
            name = core.substring(2, 22);
            pnr = core.substring(23, 30);
            from = core.substring(30, 33);
            to = core.substring(33, 36);
            carrier = core.substring(36, 39);
            flightNo = core.substring(39, 44);
            julian = core.substring(44, 47);
            compartment = core.substring(47, 48);
            seat = core.substring(48, 52);
            seq = core.substring(52, 57);
        } else {
            Matcher m = LENIENT.matcher(core);
            if (!m.matches()) throw invalid("не удалось разобрать обязательную часть");
            name = m.group(2);
            pnr = m.group(4);
            from = m.group(5);
            to = m.group(6);
            carrier = m.group(7);
            flightNo = m.group(8);
            julian = m.group(9);
            compartment = m.group(10);
            seat = m.group(11);
            seq = m.group(12);
        }

        String[] names = name.trim().split("/", 2);
        String surname = names[0].trim();
        String given = names.length > 1 ? names[1].trim() : "";
        carrier = carrier.trim();
        flightNo = flightNo.trim();
        pnr = pnr.trim();
        if (surname.isEmpty() || pnr.isEmpty() || carrier.isEmpty() || flightNo.isEmpty()
                || !from.matches("[A-Z]{3}") || !to.matches("[A-Z]{3}") || !julian.matches("\\d{3}")) {
            throw invalid("обязательные поля пусты или повреждены");
        }

        return new BoardingPass(surname, given, pnr, from, to, carrier, carrier + stripZeros(flightNo),
                resolveDate(Integer.parseInt(julian), today), stripZeros(seat.trim()), compartment.trim(),
                stripZeros(seq.trim()), phone);
    }

    private static String extractPhone(String barcode) {
        Matcher tagged = PHONE_TAG.matcher(barcode);
        if (tagged.find()) {
            return tagged.group(1).replace("-", "");
        }
        if (barcode.length() > 60) {
            Matcher tail = TRAILING_PHONE.matcher(barcode.substring(60));
            if (tail.find()) {
                return tail.group(1);
            }
        }
        return null;
    }

    private static String stripPhoneSuffix(String barcode) {
        Matcher tagged = PHONE_TAG.matcher(barcode);
        if (tagged.find()) {
            return barcode.substring(0, tagged.start()).stripTrailing();
        }
        if (barcode.length() > 60) {
            Matcher tail = TRAILING_PHONE.matcher(barcode.substring(60));
            if (tail.find()) {
                return barcode.substring(0, 60 + tail.start()).stripTrailing();
            }
        }
        return barcode;
    }

    /** В штрихкоде только день года: берём тот год (−1/0/+1), при котором дата ближе всего к сегодня. */
    private static LocalDate resolveDate(int dayOfYear, LocalDate today) {
        LocalDate best = null;
        for (int year = today.getYear() - 1; year <= today.getYear() + 1; year++) {
            try {
                LocalDate d = LocalDate.ofYearDay(year, dayOfYear);
                if (best == null || Math.abs(ChronoUnit.DAYS.between(d, today))
                        < Math.abs(ChronoUnit.DAYS.between(best, today))) {
                    best = d;
                }
            } catch (DateTimeException ignored) {
                // 366-й день в невисокосном году
            }
        }
        if (best == null) throw invalid("некорректный день года");
        return best;
    }

    private static String stripZeros(String s) {
        String r = s.replaceFirst("^0+(?=.)", "");
        return r.isEmpty() ? s : r;
    }

    private static AppException invalid(String why) {
        return new AppException(ErrorCode.BCBP_INVALID, "Штрихкод не разобран: " + why);
    }
}
