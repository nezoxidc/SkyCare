package ru.skycare.notification.application;

import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import ru.skycare.caseflow.domain.ServiceOrderEvents.ServiceIssued;
import ru.skycare.flight.domain.FlightEvents.FlightDelayUpdated;

/**
 * Подписчик доменных событий для отправки уведомлений во внешний SMS/push-шлюз
 * при обновлении задержки рейса и при оформлении услуги пассажиру.
 */
@Service
public class NotificationListener {
    public static final int ORDER = 30;

    private final NotificationGateway gateway;

    public NotificationListener(NotificationGateway gateway) {
        this.gateway = gateway;
    }

    @EventListener
    @Order(NotificationListener.ORDER)
    public void on(FlightDelayUpdated e) {
        String commentPart = (e.comment() != null && !e.comment().isBlank()) ? " (" + e.comment() + ")" : "";
        String msg = "Рейс " + e.flightNumber() + " задержан на " + e.delayMinutes()
                + " мин" + commentPart + ". Проверьте положенные услуги в SkyCare.";
        gateway.send("sms", "flight:" + e.flightNumber(), msg, e.flightNumber(), null);
    }

    @EventListener
    @Order(NotificationListener.ORDER)
    public void on(ServiceIssued e) {
        String msg = "Оформлена услуга (" + e.ctx().serviceType().value() + "): "
                + e.providerName() + ", код " + e.reference() + ".";
        gateway.send("push", "case:" + e.ctx().caseId(), msg, e.ctx().flightNumber(), e.ctx().caseId());
    }
}
