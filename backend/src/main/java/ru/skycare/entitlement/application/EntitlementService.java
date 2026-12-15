package ru.skycare.entitlement.application;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import ru.skycare.entitlement.domain.DayPart;
import ru.skycare.entitlement.domain.Entitlement;
import ru.skycare.entitlement.domain.EntitlementAssessment;
import ru.skycare.entitlement.domain.EntitlementPolicy;
import ru.skycare.entitlement.domain.Rules;
import ru.skycare.entitlement.domain.ServiceType;

/** Единая точка расчёта прав. Принимает только время и задержку — про рейсы и обращения ничего не знает. */
@Service
public class EntitlementService {
    private final Rules rules;
    private final Map<ServiceType, EntitlementPolicy> policies = new EnumMap<>(ServiceType.class);

    public EntitlementService(Rules rules, List<EntitlementPolicy> policyBeans) {
        this.rules = rules;
        policyBeans.forEach(p -> policies.put(p.type(), p));
        for (ServiceType type : ServiceType.values()) {
            if (!policies.containsKey(type)) {
                throw new IllegalStateException("Не задана политика прав для " + type);
            }
        }
    }

    public Rules rules() { return rules; }

    public EntitlementAssessment assess(LocalDateTime scheduledDeparture, int delayMinutes) {
        DayPart part = rules.dayPartOf(scheduledDeparture);
        List<Entitlement> all = new ArrayList<>();
        for (ServiceType type : ServiceType.values()) all.add(policies.get(type).evaluate(delayMinutes, part));
        return new EntitlementAssessment(delayMinutes, part, rules.version(), List.copyOf(all));
    }

    public Entitlement evaluate(LocalDateTime scheduledDeparture, int delayMinutes, ServiceType type) {
        return policies.get(type).evaluate(delayMinutes, rules.dayPartOf(scheduledDeparture));
    }
}
