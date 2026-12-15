package ru.skycare.common.web;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

/** Разбор query-параметров в одном месте, чтобы ошибки выглядели одинаково во всех методах. */
public final class RequestParams {
    private RequestParams() {}

    /** Пустое значение → null. */
    public static LocalDate date(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Дата должна быть в формате ГГГГ-ММ-ДД: " + raw);
        }
    }

    public static LocalDate requireDate(String raw, String name) {
        LocalDate d = date(raw);
        if (d == null) throw new AppException(ErrorCode.BAD_REQUEST, "Нужен параметр " + name);
        return d;
    }

    /** Значение enum в нижнем регистре, как в контракте (delayed, manual_required). Пустое → null. */
    public static <E extends Enum<E>> E enumValue(Class<E> type, String raw, String name) {
        if (raw == null || raw.isBlank()) return null;
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equalsIgnoreCase(raw)) return constant;
        }
        throw new AppException(ErrorCode.BAD_REQUEST, "Недопустимое значение параметра " + name + ": " + raw);
    }
}
