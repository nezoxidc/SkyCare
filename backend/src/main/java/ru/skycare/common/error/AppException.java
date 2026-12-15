package ru.skycare.common.error;

import java.util.Map;

/** Ожидаемая ошибка бизнес-логики. Не знает про HTTP: статус берётся из {@link ErrorCode}. */
public class AppException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final transient Map<String, Object> details;

    public AppException(ErrorCode code, String message) {
        this(code, message, Map.of());
    }

    public AppException(ErrorCode code, String message, Map<String, Object> details) {
        super(message);
        this.code = code;
        this.details = details;
    }

    public ErrorCode code() { return code; }

    public Map<String, Object> details() { return details; }
}
