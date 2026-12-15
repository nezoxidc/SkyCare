package ru.skycare.partner.transfer.application;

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
import ru.skycare.partner.client.application.PartnerEmulatorClient.TransferAssignmentRequest;
import ru.skycare.partner.client.application.PartnerEmulatorClient.TransferAssignmentResponse;

/**
 * Выделяет место в трансфере: при активном внешнем API партнёра назначает шаттл по HTTP,
 * а в автономном режиме возвращает локальную заглушку. Нет мест или сбой API → ручной режим.
 */
@Service
public class TransferProvisioner implements ServiceProvisioner {
    private static final String REMOTE_PREFIX = "REMOTE:";

    private final PartnerEmulatorClient partnerClient;

    public TransferProvisioner() {
        this(PartnerEmulatorClient.disabled());
    }

    @Autowired
    public TransferProvisioner(PartnerEmulatorClient partnerClient) {
        this.partnerClient = partnerClient == null ? PartnerEmulatorClient.disabled() : partnerClient;
    }

    @Override
    public ServiceType type() { return ServiceType.TRANSFER; }

    @Override
    public Allocation allocate(Flight flight, int orderNumber) {
        return allocate(null, flight, orderNumber);
    }

    @Override
    public Allocation allocate(Case caze, Flight flight, int orderNumber) {
        if (!partnerClient.isEnabled()) {
            return Allocation.issued("TR-01", "Трансфер аэропорт — отель", null,
                    String.format("TRN-%04d", orderNumber), null, "Посадка по посадочному талону");
        }

        TransferAssignmentRequest req = new TransferAssignmentRequest(
                flight.origin(),
                "to_hotel",
                passengerName(caze),
                flight.flightNumber(),
                caze == null ? "" : nonBlank(caze.pnr(), ""));

        PartnerCallResult<TransferAssignmentResponse> res = partnerClient.assignTransfer(req);
        if (res.isOk()) {
            TransferAssignmentResponse a = res.data();
            String providerId = nonBlank(a.transferId(), "TR-EXT");
            String vehicle = nonBlank(a.vehicleNumber(), "");
            String route = buildRoute(a.departureLocation(), a.arrivalLocation());
            String providerName = !vehicle.isEmpty()
                    ? "Шаттл " + vehicle
                    : (!route.isEmpty() ? route : "Трансфер аэропорт — отель");
            String address = !route.isEmpty() ? route : nonBlank(a.departureLocation(), null);
            String reference = nonBlank(a.assignmentId(), String.format("TRN-%04d", orderNumber));
            String depTime = nonBlank(a.departureTime(), "");
            String note = depTime.isEmpty()
                    ? "Посадка по посадочному талону"
                    : "Посадка по посадочному талону, отправление " + shortTime(depTime);
            return Allocation.issued(providerId, providerName, address, reference, REMOTE_PREFIX + reference, note);
        }
        if (res.isNoCapacity()) {
            return Allocation.manualRequired(ReasonCode.NO_QUOTA,
                    "Свободных мест на трансфер нет — нужен сотрудник авиакомпании");
        }
        return Allocation.manualRequired(ReasonCode.PARTNER_UNAVAILABLE,
                "API трансферов временно недоступен — нужен сотрудник авиакомпании");
    }

    @Override
    public void release(ServiceOrder order) {
        String ref = order.resourceRef();
        if (ref != null && ref.startsWith(REMOTE_PREFIX) && partnerClient.isEnabled()) {
            partnerClient.cancelTransferAssignment(ref.substring(REMOTE_PREFIX.length()));
        }
    }

    private static String passengerName(Case caze) {
        if (caze == null) return "PASSENGER";
        String full = ((caze.surname() == null ? "" : caze.surname()) + " "
                + (caze.givenName() == null ? "" : caze.givenName())).trim();
        return full.isEmpty() ? "PASSENGER" : full;
    }

    private static String buildRoute(String dep, String arr) {
        String d = dep == null ? "" : dep.trim();
        String a = arr == null ? "" : arr.trim();
        if (d.isEmpty() && a.isEmpty()) return "";
        if (a.isEmpty()) return d;
        if (d.isEmpty()) return a;
        return d + " → " + a;
    }

    private static String shortTime(String iso) {
        String clean = iso.replace('T', ' ');
        return clean.length() >= 16 ? clean.substring(0, 16) : clean;
    }

    private static String nonBlank(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }
}
