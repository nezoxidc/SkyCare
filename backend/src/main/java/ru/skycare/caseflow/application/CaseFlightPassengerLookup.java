package ru.skycare.caseflow.application;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.dcs.application.DcsService;
import ru.skycare.dcs.domain.StoredCheckIn;
import ru.skycare.flight.application.FlightPassenger;
import ru.skycare.flight.application.FlightPassengerLookup;
import ru.skycare.flight.domain.Flight;

/**
 * Реализация порта FlightPassengerLookup: объединяет посадочные талоны из DCS (data.passes)
 * с активными обращениями SkyCare (case_id / case_status).
 */
@Service
public class CaseFlightPassengerLookup implements FlightPassengerLookup {
    private final DcsService dcs;
    private final CaseRepository cases;

    public CaseFlightPassengerLookup(DcsService dcs, CaseRepository cases) {
        this.dcs = dcs;
        this.cases = cases;
    }

    @Override
    public List<FlightPassenger> findForFlight(Flight flight) {
        Map<String, Case> byKey = new LinkedHashMap<>();
        for (Case c : cases.findByFlightId(flight.id())) {
            byKey.put(key(c.surname(), c.pnr()), c);
        }

        List<StoredCheckIn> checkIns = dcs.checkInsForFlight(flight.flightNumber(), flight.flightDate());
        return checkIns.stream()
                .map(c -> {
                    String surname = safe(c.surname());
                    String givenName = safe(c.givenName());
                    String fullName = (surname + " " + givenName).trim();
                    Case activeCase = byKey.get(key(c.surname(), c.pnr()));
                    return new FlightPassenger(
                            fullName,
                            surname,
                            givenName,
                            safe(c.pnr()),
                            safe(c.seat()),
                            c.phone(),
                            c.barcode(),
                            c.checkedInAt(),
                            activeCase != null ? activeCase.id() : null,
                            activeCase != null ? activeCase.status().value() : null);
                })
                .sorted(Comparator.comparing(FlightPassenger::seat)
                        .thenComparing(FlightPassenger::fullName))
                .toList();
    }

    private static String key(String surname, String pnr) {
        return safe(surname).toUpperCase(Locale.ROOT) + "|" + safe(pnr).toUpperCase(Locale.ROOT);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
