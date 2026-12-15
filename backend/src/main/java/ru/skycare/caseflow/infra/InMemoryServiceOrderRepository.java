package ru.skycare.caseflow.infra;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.caseflow.domain.ServiceOrderRepository;
import ru.skycare.entitlement.domain.ServiceType;

@Repository
public class InMemoryServiceOrderRepository implements ServiceOrderRepository {
    private final Map<String, ServiceOrder> byId = new LinkedHashMap<>();

    @Override
    public synchronized Optional<ServiceOrder> findById(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    @Override
    public synchronized List<ServiceOrder> findByCaseId(String caseId) {
        return byId.values().stream().filter(o -> o.caseId().equals(caseId)).toList();
    }

    @Override
    public synchronized List<ServiceOrder> findAll() {
        return new ArrayList<>(byId.values());
    }

    @Override
    public synchronized List<ServiceOrder> findByProvider(ServiceType type, String providerId) {
        return byId.values().stream()
                .filter(o -> o.serviceType() == type && providerId.equals(o.providerId())).toList();
    }

    @Override
    public synchronized Optional<ServiceOrder> findActive(String caseId, ServiceType type) {
        return byId.values().stream()
                .filter(o -> o.caseId().equals(caseId) && o.serviceType() == type && o.status().isActive())
                .findFirst();
    }

    @Override
    public synchronized Optional<ServiceOrder> findLast(String caseId, ServiceType type) {
        ServiceOrder last = null;
        for (ServiceOrder o : byId.values()) {
            if (o.caseId().equals(caseId) && o.serviceType() == type) last = o;
        }
        return Optional.ofNullable(last);
    }

    @Override
    public synchronized boolean addIfNoActive(ServiceOrder order) {
        if (findActive(order.caseId(), order.serviceType()).isPresent()) return false;
        byId.put(order.id(), order);
        return true;
    }

    @Override
    public synchronized void save(ServiceOrder order) {
        byId.put(order.id(), order);
    }
}
