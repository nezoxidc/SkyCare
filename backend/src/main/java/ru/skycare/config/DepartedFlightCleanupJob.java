package ru.skycare.config;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.flight.domain.FlightRepository;

/**
 * Периодическая очистка вылетевших рейсов (по эффективному времени вылета в МСК)
 * и связанных с ними обращений пассажиров.
 * Рейсы с задержкой, у которых плановый вылет прошёл, но фактический вылет ещё в будущем, не удаляются.
 */
@Component
@ConditionalOnProperty(name = "skycare.flights.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class DepartedFlightCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(DepartedFlightCleanupJob.class);

    private final FlightRepository flights;
    private final CaseRepository cases;
    private final Clock clock;

    public DepartedFlightCleanupJob(FlightRepository flights, CaseRepository cases, Clock clock) {
        this.flights = flights;
        this.cases = cases;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${skycare.flights.cleanup-interval-ms:60000}")
    public int cleanupDepartedFlights() {
        LocalDateTime cutoff = LocalDateTime.now(clock);
        List<String> deletedFlightIds = flights.deleteDepartedBefore(cutoff);
        if (deletedFlightIds.isEmpty()) {
            return 0;
        }
        int prunedCases = cases.deleteByFlightIds(deletedFlightIds);
        log.info("Removed {} departed flights (cutoff={} MSK) and pruned {} cases: {}",
                deletedFlightIds.size(), cutoff, prunedCases, deletedFlightIds);
        return deletedFlightIds.size();
    }
}
