package ru.skycare.common.error;

/** Все коды ошибок контракта и соответствующий им HTTP-статус — в одном месте. */
public enum ErrorCode {
    BAD_REQUEST(400),
    UNAUTHORIZED(401),
    FORBIDDEN(403),
    NOT_FOUND(404),
    CASE_NOT_FOUND(404),
    FLIGHT_NOT_FOUND(404),
    SERVICE_NOT_FOUND(404),
    HOTEL_NOT_FOUND(404),
    PASSENGER_NOT_IN_DCS(404),
    METHOD_NOT_ALLOWED(405),
    NOT_ENTITLED(409),
    ALREADY_ISSUED(409),
    ALREADY_REDEEMED(409),
    DUPLICATE_CHECK_IN(409),
    SERVICE_CANCELLED(409),
    INVALID_STATE(409),
    QUOTA_BELOW_BOOKED(409),
    CASE_EXPIRED(410),
    BCBP_INVALID(422),
    INVALID_DELAY(422),
    INTERNAL_ERROR(500);

    private final int httpStatus;

    ErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
