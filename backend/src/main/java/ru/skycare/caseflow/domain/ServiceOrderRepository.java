package ru.skycare.caseflow.domain;

import java.util.List;
import java.util.Optional;
import ru.skycare.entitlement.domain.ServiceType;

public interface ServiceOrderRepository {
    Optional<ServiceOrder> findById(String id);

    List<ServiceOrder> findByCaseId(String caseId);

    List<ServiceOrder> findAll();

    List<ServiceOrder> findByProvider(ServiceType type, String providerId);

    /** Действующая (не снятая) услуга данного вида по обращению. */
    Optional<ServiceOrder> findActive(String caseId, ServiceType type);

    /** Последняя услуга данного вида, в том числе снятая. */
    Optional<ServiceOrder> findLast(String caseId, ServiceType type);

    /**
     * Атомарно добавляет услугу, если по обращению ещё нет действующей такого же вида.
     * В PostgreSQL это уникальный частичный индекс.
     */
    boolean addIfNoActive(ServiceOrder order);

    void save(ServiceOrder order);
}
