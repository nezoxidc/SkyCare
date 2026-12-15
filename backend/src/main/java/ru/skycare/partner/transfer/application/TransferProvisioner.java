package ru.skycare.partner.transfer.application;

import org.springframework.stereotype.Service;
import ru.skycare.caseflow.application.ServiceProvisioner;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;

/**
 * Заглушка MVP: трансфер выдаётся без места в конкретном рейсе автобуса.
 * TODO (раздел 4 TODO.md): рейсы трансфера, вместимость, manifest, код WRONG_RUN.
 */
@Service
public class TransferProvisioner implements ServiceProvisioner {

    @Override
    public ServiceType type() { return ServiceType.TRANSFER; }

    @Override
    public Allocation allocate(Flight flight, int orderNumber) {
        return Allocation.issued("TR-01", "Трансфер аэропорт — отель", null, String.format("TRN-%04d", orderNumber),
                null, "Посадка по посадочному талону");
    }

    @Override
    public void release(ServiceOrder order) {
        // ресурса нет — возвращать нечего
    }
}
