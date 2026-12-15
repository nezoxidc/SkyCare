package ru.skycare.report.application;

import java.util.EnumMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.FlightRepository;
import ru.skycare.flight.domain.FlightStatus;
import ru.skycare.report.domain.OperationsRepository;
import ru.skycare.report.domain.OperationsSnapshot;

@Service
public class ReportService {
    private final FlightRepository flights;
    private final CaseRepository cases;
    private final ServiceOrderRepository orders;
    private final OperationsRepository operations;

    public ReportService(FlightRepository flights, CaseRepository cases, ServiceOrderRepository orders) {
        this(flights, cases, orders, OperationsSnapshot::empty);
    }

    @Autowired
    public ReportService(FlightRepository flights, CaseRepository cases, ServiceOrderRepository orders,
                         OperationsRepository operations) {
        this.flights = flights;
        this.cases = cases;
        this.orders = orders;
        this.operations = operations;
    }

    public OperationsSnapshot operations() {
        return operations.snapshot();
    }

    /** «Выдано» включает уже оказанные; снятые и ждущие сотрудника в него не входят. */
    public Summary summary() {
        int delayed = (int) flights.findAll().stream().filter(f -> f.status() == FlightStatus.DELAYED).count();
        int issued = 0, redeemed = 0, manual = 0;
        Map<ServiceType, Integer> byType = new EnumMap<>(ServiceType.class);
        for (ServiceType t : ServiceType.values()) byType.put(t, 0);
        for (ServiceOrder o : orders.findAll()) {
            switch (o.status()) {
                case ISSUED -> { issued++; byType.merge(o.serviceType(), 1, Integer::sum); }
                case REDEEMED, COMPLETED -> {
                    issued++;
                    redeemed++;
                    byType.merge(o.serviceType(), 1, Integer::sum);
                }
                case MANUAL_REQUIRED -> manual++;
                case CANCELLED -> { }
            }
        }
        return new Summary(delayed, cases.count(), issued, redeemed, manual, byType);
    }
}
