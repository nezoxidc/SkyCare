package ru.skycare.caseflow.application;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.stereotype.Service;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.auth.domain.User;
import ru.skycare.caseflow.domain.Case;
import ru.skycare.caseflow.domain.CaseRepository;
import ru.skycare.common.error.AppException;
import ru.skycare.common.error.ErrorCode;

/** Кто может работать с обращением: пассажир по своему case_token либо сотрудник авиакомпании. */
@Service
public class CaseAccessService {
    private final AccessControl access;
    private final CaseRepository cases;
    private final Clock clock;

    public CaseAccessService(AccessControl access, CaseRepository cases, Clock clock) {
        this.access = access;
        this.cases = cases;
        this.clock = clock;
    }

    /** Возвращает имя актора для журнала: логин сотрудника или «passenger». */
    public String requireAccess(String authorizationHeader, String caseId) {
        String token = access.bearerToken(authorizationHeader);
        Optional<User> staff = access.findUser(token);
        if (staff.isPresent()) {
            return access.requireRole(staff.get(), Role.AIRLINE_STAFF).login();
        }
        Case c = cases.findByToken(token)
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHORIZED, "Нет или недействителен токен"));
        if (!c.id().equals(caseId)) {
            throw new AppException(ErrorCode.FORBIDDEN, "Токен выдан на другое обращение");
        }
        if (c.isExpiredAt(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.CASE_EXPIRED, "Истёк срок токена обращения");
        }
        return "passenger";
    }
}
