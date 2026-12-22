package ru.skycare.admin.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.skycare.auth.application.AccessControl;
import ru.skycare.auth.domain.Role;
import ru.skycare.notification.application.NotificationChannelInfo;
import ru.skycare.notification.application.NotificationDispatcher;

/** Просмотр статуса подключаемых каналов уведомлений (только администратор). */
@RestController
@Tag(name = "Администрирование", description = "Доступ к эмуляторам, статус каналов уведомлений и генерация штрихкодов (строго admin)")
public class AdminNotificationController {
    private static final String AUTH = "Authorization";

    private final AccessControl access;
    private final NotificationDispatcher dispatcher;

    public AdminNotificationController(AccessControl access, NotificationDispatcher dispatcher) {
        this.access = access;
        this.dispatcher = dispatcher;
    }

    @GetMapping("/api/v1/admin/notifications/channels")
    @Operation(
            summary = "Статус каналов уведомлений",
            description = "СТРОГО роль admin (Bearer). Возвращает список зарегистрированных каналов (sms, telegram, max, webhook) с флагами enabled и selected.")
    public List<NotificationChannelInfo> channels(@RequestHeader(value = AUTH, required = false) String authHeader) {
        access.requireStrict(authHeader, Role.ADMIN);
        return dispatcher.channelStatuses();
    }
}
