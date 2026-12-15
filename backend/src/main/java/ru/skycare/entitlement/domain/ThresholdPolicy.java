package ru.skycare.entitlement.domain;

import ru.skycare.common.ReasonCode;

/** Общая часть политик вида «положено, если ожидание превышает порог». */
public abstract class ThresholdPolicy implements EntitlementPolicy {

    /** Порог в минутах для данного времени суток. */
    protected abstract int thresholdFor(DayPart dayPart);

    protected abstract ReasonCode grantedCode();

    /** Подписывать ли в объяснении время суток (для багажа порог от него не зависит). */
    protected boolean mentionsDayPart() { return true; }

    @Override
    public Entitlement evaluate(int waitMinutes, DayPart dayPart) {
        int threshold = thresholdFor(dayPart);
        boolean entitled = waitMinutes > threshold;
        String label = mentionsDayPart() ? " (" + (dayPart == DayPart.NIGHT ? "ночное" : "дневное") + " время)" : "";
        String text = "Ожидание " + duration(waitMinutes) + (entitled ? " превышает" : " не превышает")
                + " порог " + duration(threshold) + label;
        return new Entitlement(type(), entitled, waitMinutes, threshold, dayPart,
                entitled ? grantedCode() : ReasonCode.NOT_ENTITLED, text);
    }

    static String duration(int minutes) {
        int h = minutes / 60, m = minutes % 60;
        if (h == 0) return m + " мин";
        if (m == 0) return h + " ч";
        return h + " ч " + m + " мин";
    }
}
