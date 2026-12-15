package ru.skycare.partner.client.application;

/** Результат обращения к внешнему API партнёра: успех, нет мест (409) или сервис недоступен (503 / сеть). */
public record PartnerCallResult<T>(Status status, T data, String errorMessage) {

    public enum Status {
        OK,
        NO_CAPACITY,
        UNAVAILABLE
    }

    public boolean isOk() {
        return status == Status.OK && data != null;
    }

    public boolean isNoCapacity() {
        return status == Status.NO_CAPACITY;
    }

    public boolean isUnavailable() {
        return status == Status.UNAVAILABLE;
    }

    public static <T> PartnerCallResult<T> ok(T data) {
        return new PartnerCallResult<>(Status.OK, data, null);
    }

    public static <T> PartnerCallResult<T> noCapacity(String message) {
        return new PartnerCallResult<>(Status.NO_CAPACITY, null, message);
    }

    public static <T> PartnerCallResult<T> unavailable(String message) {
        return new PartnerCallResult<>(Status.UNAVAILABLE, null, message);
    }
}
