package ru.skycare.caseflow.application;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;

/** Выбирает партнёра по виду услуги. Если для какого-то вида партнёра нет — приложение не стартует. */
@Service
public class ProvisionerRegistry {
    private final Map<ServiceType, ServiceProvisioner> byType = new EnumMap<>(ServiceType.class);

    public ProvisionerRegistry(List<ServiceProvisioner> provisioners) {
        provisioners.forEach(p -> byType.put(p.type(), p));
        for (ServiceType type : ServiceType.values()) {
            if (!byType.containsKey(type)) {
                throw new IllegalStateException("Не подключён партнёр для услуги " + type);
            }
        }
    }

    public Allocation allocate(ServiceType type, Flight flight, int orderNumber) {
        return byType.get(type).allocate(flight, orderNumber);
    }

    public Allocation allocate(ServiceType type, Case caze, Flight flight, int orderNumber) {
        return byType.get(type).allocate(caze, flight, orderNumber);
    }

    public void release(ServiceOrder order) {
        if (order.resourceRef() == null) return;
        byType.get(order.serviceType()).release(order);
        order.clearResource();
    }
}
