package ru.skycare.partner.hotel.infra;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import ru.skycare.partner.hotel.domain.QuotaRepository;
import ru.skycare.partner.hotel.domain.QuotaSnapshot;

@Repository
public class InMemoryQuotaRepository implements QuotaRepository {
    private static final class Counter {
        int total;
        int booked;
    }

    private final Map<String, Counter> counters = new HashMap<>();

    private static String key(String hotelId, LocalDate date) { return hotelId + "|" + date; }

    @Override
    public synchronized QuotaSnapshot get(String hotelId, LocalDate date) {
        Counter c = counters.get(key(hotelId, date));
        return c == null ? new QuotaSnapshot(0, 0) : new QuotaSnapshot(c.total, c.booked);
    }

    @Override
    public synchronized boolean tryReserve(String hotelId, LocalDate date) {
        Counter c = counters.get(key(hotelId, date));
        if (c == null || c.booked >= c.total) return false;
        c.booked++;
        return true;
    }

    @Override
    public synchronized void release(String hotelId, LocalDate date) {
        Counter c = counters.get(key(hotelId, date));
        if (c != null && c.booked > 0) c.booked--;
    }

    @Override
    public synchronized Optional<QuotaSnapshot> updateTotal(String hotelId, LocalDate date, int total) {
        Counter c = counters.computeIfAbsent(key(hotelId, date), k -> new Counter());
        if (total < c.booked) return Optional.empty();
        c.total = total;
        return Optional.of(new QuotaSnapshot(c.total, c.booked));
    }
}
