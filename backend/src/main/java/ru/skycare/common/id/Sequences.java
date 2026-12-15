package ru.skycare.common.id;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** Именованные счётчики (CASE-0001, SRV-0001, LOG-0001). С PostgreSQL заменяются на SEQUENCE. */
@Component
public class Sequences {
    private final Map<String, AtomicInteger> counters = new ConcurrentHashMap<>();

    public int next(String name) {
        return counters.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet();
    }
}
