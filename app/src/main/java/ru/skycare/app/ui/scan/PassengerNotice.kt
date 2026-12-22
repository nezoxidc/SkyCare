package ru.skycare.app.ui.scan

import ru.skycare.app.core.ServiceType
import ru.skycare.app.data.api.CaseDto
import ru.skycare.app.ui.common.statusTitle
import java.time.LocalDateTime

data class PassengerNotice(
    val title: String,
    val detail: String,
    val services: Boolean = false,
    val time: LocalDateTime = LocalDateTime.now(),
    val unread: Boolean = true,
)

internal fun CaseDto.changesSince(previous: CaseDto?): List<PassengerNotice> = buildList {
    val old = previous?.flight
    if (old != null && (flight.actualDeparture != old.actualDeparture ||
            flight.scheduledDeparture != old.scheduledDeparture || flight.status != old.status ||
            flight.delayMinutes != old.delayMinutes)) {
        val departure = flight.actualDeparture ?: flight.scheduledDeparture
        val status = when (flight.status) {
            "delayed" -> "Задержка ${flight.delayMinutes} мин"
            "departed" -> "Вылетел"
            "scheduled" -> "По расписанию"
            "cancelled" -> "Рейс отменён"
            else -> "Статус изменился"
        }
        add(PassengerNotice("Рейс ${flight.flightNumber}", "$status · ${departure.take(16).replace('T', ' ')}"))
    }
    val available = entitlements.filter { it.entitled }.map { it.serviceType }.toSet()
    val before = previous?.entitlements?.filter { it.entitled }?.map { it.serviceType }?.toSet()
    if (previous == null || available != before) {
        val names = available.joinToString { ServiceType.fromCode(it)?.title ?: it }
        add(PassengerNotice("Проверка услуг", when {
            entitlements.isEmpty() -> "Информации об услугах пока нет"
            names.isBlank() -> "Сейчас нет доступных услуг"
            else -> "Вам доступны услуги — $names"
        }, true))
    }
    services.forEach { service ->
        val prior = previous?.services?.find { it.id == service.id }
        if (service != prior) {
            val name = ServiceType.fromCode(service.serviceType)?.title ?: service.serviceType
            val details = listOfNotNull(statusTitle(service.status), service.providerName,
                service.scheduledAt?.take(16)?.replace('T', ' '), service.note).joinToString(" · ")
            add(PassengerNotice(name, details, true))
        }
    }
}
