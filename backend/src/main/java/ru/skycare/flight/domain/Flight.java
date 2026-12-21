package ru.skycare.flight.domain;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

/** Рейс. Задержка вычисляется из планового и фактического вылета, а не хранится отдельным числом. */
public final class Flight {
    private final String id;
    private final String carrier;
    private final String flightNumber;
    private final LocalDate flightDate;
    private final String origin;
    private final String destination;
    private final LocalDateTime scheduledDeparture;
    private LocalDateTime actualDeparture;   // null, пока задержка не введена
    private DelaySource delaySource;
    private String delayReason;

    public Flight(String id, String carrier, String flightNumber, LocalDate flightDate, String origin,
                  String destination, LocalDateTime scheduledDeparture) {
        this.id = id;
        this.carrier = carrier;
        this.flightNumber = flightNumber;
        this.flightDate = flightDate;
        this.origin = origin;
        this.destination = destination;
        this.scheduledDeparture = scheduledDeparture;
    }

    public String id() { return id; }
    public String carrier() { return carrier; }
    public String flightNumber() { return flightNumber; }
    public LocalDate flightDate() { return flightDate; }
    public String origin() { return origin; }
    public String destination() { return destination; }
    public LocalDateTime scheduledDeparture() { return scheduledDeparture; }
    public LocalDateTime actualDeparture() { return actualDeparture; }

    /** Эффективное время вылета (МСК): фактическое при задержке, иначе плановое. */
    public LocalDateTime effectiveDeparture() {
        return actualDeparture != null ? actualDeparture : scheduledDeparture;
    }

    public DelaySource delaySource() { return delaySource; }
    public String delayReason() { return delayReason; }

    public int delayMinutes() {
        if (actualDeparture == null) return 0;
        return (int) Math.max(0, Duration.between(scheduledDeparture, actualDeparture).toMinutes());
    }

    public FlightStatus status() {
        return delayMinutes() > 0 ? FlightStatus.DELAYED : FlightStatus.SCHEDULED;
    }

    /** Ввод фактического вылета. Раньше расписания быть не может. */
    public void applyDelay(LocalDateTime actual, DelaySource source) {
        applyDelay(actual, source, null);
    }

    /** Ввод фактического вылета с причиной задержки. */
    public void applyDelay(LocalDateTime actual, DelaySource source, String reason) {
        if (actual.isBefore(scheduledDeparture)) {
            throw new AppException(ErrorCode.INVALID_DELAY, "Факт вылета раньше расписания");
        }
        this.actualDeparture = actual;
        this.delaySource = source == null ? DelaySource.MANUAL : source;
        this.delayReason = (reason == null || reason.isBlank()) ? null : reason.trim();
    }
}
