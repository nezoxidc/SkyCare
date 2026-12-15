package ru.skycare.partner.baggage.application;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.application.ServiceProvisioner;
import ru.skycare.caseflow.domain.Allocation;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.ServiceOrder;
import ru.skycare.common.ReasonCode;
import ru.skycare.entitlement.domain.ServiceType;
import ru.skycare.flight.domain.Flight;
import ru.skycare.partner.client.application.PartnerCallResult;
import ru.skycare.partner.client.application.PartnerEmulatorClient;
import ru.skycare.partner.client.application.PartnerEmulatorClient.BaggageStoreRequest;
import ru.skycare.partner.client.application.PartnerEmulatorClient.BaggageStoreResponse;

/**
 * Выделяет ячейку камеры хранения: при активном внешнем API партнёра занимает ячейку по HTTP,
 * а в автономном режиме возвращает локальную заглушку. Нет ячеек или сбой API → ручной режим.
 */
@Service
public class BaggageProvisioner implements ServiceProvisioner {
    private static final String REMOTE_PREFIX = "REMOTE:";

    private final PartnerEmulatorClient partnerClient;

    public BaggageProvisioner() {
        this(PartnerEmulatorClient.disabled());
    }

    @Autowired
    public BaggageProvisioner(PartnerEmulatorClient partnerClient) {
        this.partnerClient = partnerClient == null ? PartnerEmulatorClient.disabled() : partnerClient;
    }

    @Override
    public ServiceType type() { return ServiceType.BAGGAGE; }

    @Override
    public Allocation allocate(Flight flight, int orderNumber) {
        return allocate(null, flight, orderNumber);
    }

    @Override
    public Allocation allocate(Case caze, Flight flight, int orderNumber) {
        if (!partnerClient.isEnabled()) {
            return Allocation.issued("ST-01", "Камера хранения", null,
                    String.format("LCK-%04d", orderNumber), null,
                    "Приём и выдача багажа по посадочному талону");
        }

        BaggageStoreRequest req = new BaggageStoreRequest(
                flight.origin(),
                passengerName(caze),
                flight.flightNumber(),
                caze == null ? "" : nonBlank(caze.pnr(), ""),
                18.0,
                "checked");

        PartnerCallResult<BaggageStoreResponse> res = partnerClient.storeBaggage(req);
        if (res.isOk()) {
            BaggageStoreResponse b = res.data();
            String providerId = nonBlank(b.cellId(), "ST-EXT");
            String cellNum = nonBlank(b.cellNumber(), "");
            String providerName = !cellNum.isEmpty() ? "Ячейка " + cellNum : "Камера хранения";
            String location = nonBlank(b.location(), null);
            String reference = nonBlank(b.storageId(), String.format("LCK-%04d", orderNumber));
            String tag = nonBlank(b.baggageTag(), "");
            String note = tag.isEmpty()
                    ? "Приём и выдача багажа по посадочному талону"
                    : "Бирка " + tag + ". Приём и выдача багажа по посадочному талону";
            return Allocation.issued(providerId, providerName, location, reference, REMOTE_PREFIX + reference, note);
        }
        if (res.isNoCapacity()) {
            return Allocation.manualRequired(ReasonCode.NO_QUOTA,
                    "Свободных ячеек камеры хранения нет — нужен сотрудник авиакомпании");
        }
        return Allocation.manualRequired(ReasonCode.PARTNER_UNAVAILABLE,
                "API камеры хранения временно недоступен — нужен сотрудник авиакомпании");
    }

    @Override
    public void release(ServiceOrder order) {
        String ref = order.resourceRef();
        if (ref != null && ref.startsWith(REMOTE_PREFIX) && partnerClient.isEnabled()) {
            partnerClient.releaseBaggage(ref.substring(REMOTE_PREFIX.length()));
        }
    }

    private static String passengerName(Case caze) {
        if (caze == null) return "PASSENGER";
        String full = ((caze.surname() == null ? "" : caze.surname()) + " "
                + (caze.givenName() == null ? "" : caze.givenName())).trim();
        return full.isEmpty() ? "PASSENGER" : full;
    }

    private static String nonBlank(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }
}
