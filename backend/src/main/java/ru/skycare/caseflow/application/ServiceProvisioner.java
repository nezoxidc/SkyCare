package ru.skycare.caseflow.application;

import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;

/**
 * Порт партнёра: умеет выделить и вернуть ресурс для одного вида услуги (номер в отеле, место в трансфере,
 * ячейку). Реализации живут в модулях partner.* — обращения про конкретных партнёров ничего не знают.
 */
public interface ServiceProvisioner {
    ServiceType type();

    /** Выделить ресурс. Нет ресурса — не исключение, а {@link Allocation#manualRequired}. */
    Allocation allocate(Flight flight, int orderNumber);

    /** Выделить ресурс с контекстом пассажира (ФИО, PNR). По умолчанию делегирует в {@link #allocate(Flight, int)}. */
    default Allocation allocate(Case caze, Flight flight, int orderNumber) {
        return allocate(flight, orderNumber);
    }

    /** Вернуть ресурс, занятый услугой (order.resourceRef()). Если ресурса нет — ничего не делать. */
    void release(ServiceOrder order);
}
