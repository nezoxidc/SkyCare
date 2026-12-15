package ru.skycare.partner.baggage.application;

import org.springframework.stereotype.Service;
import ru.skycare.caseflow.application.ServiceProvisioner;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;

/**
 * Заглушка MVP: хранение багажа выдаётся без конкретной ячейки.
 * TODO (раздел 4 TODO.md): ячейки камеры хранения, статусы free/reserved/occupied.
 */
@Service
public class BaggageProvisioner implements ServiceProvisioner {

    @Override
    public ServiceType type() { return ServiceType.BAGGAGE; }

    @Override
    public Allocation allocate(Flight flight, int orderNumber) {
        return Allocation.issued("ST-01", "Камера хранения", null, String.format("LCK-%04d", orderNumber), null,
                "Приём и выдача багажа по посадочному талону");
    }

    @Override
    public void release(ServiceOrder order) {
        // ресурса нет — возвращать нечего
    }
}
