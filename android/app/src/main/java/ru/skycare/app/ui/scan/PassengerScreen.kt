package ru.skycare.app.ui.scan

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import ru.skycare.app.ui.Page
import ru.skycare.app.R
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.skycare.app.core.Fap82Evaluator
import ru.skycare.app.core.ServiceType
import ru.skycare.app.data.api.ServiceDto
import ru.skycare.app.ui.common.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
fun PassengerScreen(
    viewModel: PassengerViewModel,
    manual: Boolean,
    onManual: (Boolean) -> Unit,
    onCamera: () -> Unit,
    page: Page,
    navigate: (Page) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val case = state.case
    val hasPass = case != null || state.pass != null
    val scroll = rememberScrollState()
    LaunchedEffect(hasPass, state.error) { scroll.scrollTo(0) }

    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_plane), null, Modifier.rotate(45f), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("SkyCare", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium)
            if (hasPass && page == Page.HOME) {
                TextButton(onClick = { onManual(false); viewModel.reset() }) { Text("Другой талон") }
            }
        }
        Text(page.title, style = MaterialTheme.typography.headlineMedium)
        if (page == Page.PROFILE && hasPass) {
            Profile(state) {
                viewModel.reset()
                onManual(false)
                navigate(Page.HOME)
            }
            return@Column
        }
        if (page == Page.INBOX && hasPass) {
            Inbox(state, viewModel::markRead, navigate)
            return@Column
        }
        if (!hasPass && page != Page.HOME) {
            SectionCard("Добавьте посадочный талон") {
                Text(when (page) {
                    Page.PROFILE -> "Имя пассажира, место и номер бронирования появятся здесь после сканирования."
                    Page.INBOX -> "Здесь появятся изменения времени вылета и статусов ваших услуг."
                    else -> "Проверьте, доступны ли вам отель, трансфер и хранение багажа."
                })
                Button({ navigate(Page.HOME) }, Modifier.fillMaxWidth()) { Text("Добавить талон") }
            }
            return@Column
        }
        state.error?.let {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp)) {
                Text(it.message, Modifier.fillMaxWidth().padding(14.dp))
            }
        }
        if (state.needsLogin) LoginCard(state.loading, viewModel::login)
        if (!hasPass) {
            var booking by remember { mutableStateOf(false) }
            var pnr by remember { mutableStateOf("") }
            var surname by remember { mutableStateOf("") }
            if (state.loading) LoadingRow("Ищем бронирование…")
            SkyPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Посадочный талон", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    Icon(painterResource(R.drawable.ic_plane), null, Modifier.size(44.dp).rotate(45f),
                        tint = Color(0xFF91F8E3))
                }
                Text("Наведите камеру на код, чтобы узнать время вылета и проверить доступные услуги.")
                Button(enabled = !state.loading, onClick = onCamera, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF10479D))) {
                    Icon(painterResource(R.drawable.ic_scan), null)
                    Spacer(Modifier.width(10.dp))
                    Text("Сканировать талон")
                }
                TextButton(enabled = !state.loading, onClick = { booking = false; onManual(!manual) }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                    Text(if (manual) "Скрыть поле" else "Ввести код вручную")
                }
            }
            Text("Тестовая версия · Используйте только учебные талоны. Данные передаются по HTTP без шифрования.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(
                onClick = { booking = !booking; onManual(false) },
                enabled = !state.loading,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (booking) "Скрыть поиск" else "Найти по коду бронирования") }
            if (booking) {
                SectionCard("Поиск по брони") {
                    OutlinedTextField(pnr, { pnr = it }, Modifier.fillMaxWidth(), singleLine = true,
                        enabled = !state.loading, label = { Text("Код бронирования (PNR)") })
                    OutlinedTextField(surname, { surname = it }, Modifier.fillMaxWidth(), singleLine = true,
                        enabled = !state.loading, label = { Text("Фамилия как в билете") })
                    Button({ viewModel.findBooking(pnr, surname) }, Modifier.fillMaxWidth(),
                        enabled = !state.loading && pnr.isNotBlank() && surname.isNotBlank()) {
                        Text("Найти рейс")
                    }
                }
            }
            if (manual) {
                SectionCard("Ручной ввод") {
                    OutlinedTextField(
                        state.barcode, viewModel::onBarcodeChange, Modifier.fillMaxWidth(),
                        label = { Text("Полный код BCBP") }, minLines = 2,
                    )
                    Button(viewModel::scan, Modifier.fillMaxWidth(), enabled = state.barcode.isNotBlank()) {
                        Text("Открыть рейс")
                    }
                }
            }
            SectionCard("Помощь при задержке") {
                ServiceType.entries.forEach { type ->
                    ServiceLine(type, type.description())
                }
            }
            return@Column
        }

        if (page == Page.HOME) {
            Ticket(state)
            if (state.loading) LoadingRow("Проверяем услуги…")
            SectionCard("Мои услуги") {
                ServiceType.entries.forEach { type ->
                    val right = case?.entitlements?.find { it.serviceType == type.code }
                    val assigned = case?.services?.lastOrNull { it.serviceType == type.code && it.status != "cancelled" }
                    ServiceLine(type, assigned?.let { statusTitle(it.status) } ?: when (right?.entitled) {
                        true -> "Положено"
                        false -> "Не положено"
                        null -> if (state.loading) "Проверяем" else "Нет данных"
                    })
                }
                Button({ navigate(Page.SERVICES) }, Modifier.fillMaxWidth()) { Text("Перейти к услугам") }
            }
            state.notices.firstOrNull()?.let { event ->
                SectionCard("Последнее уведомление") {
                    Text(event.title, style = MaterialTheme.typography.titleMedium)
                    Text(event.detail)
                    TextButton({ navigate(Page.INBOX) }) { Text("Все уведомления") }
                }
            }
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Рейс ${case?.flight?.flightNumber ?: state.pass?.flightNumber}", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(viewModel::refresh, enabled = !state.loading && !state.needsLogin) { Text("Обновить") }
        }
        if (state.loading) LoadingRow("Проверяем услуги…")
        if (case != null && case.status != "active") Text("Обращение закрыто")
        if (case?.canIssue() == true) {
            Button(viewModel::issueAll, Modifier.fillMaxWidth(), enabled = !state.loading) {
                Text("Оформить доступные услуги")
            }
        }
        ServiceType.entries.forEach { type ->
            val right = case?.entitlements?.find { it.serviceType == type.code }
            val records = case?.services.orEmpty().filter { it.serviceType == type.code }
            val service = records.lastOrNull { it.status != "cancelled" } ?: records.lastOrNull()
            SectionCard("") {
                ServiceLine(type, type.description())
                when (right?.entitled) {
                    true -> StatusChip("Положено", StatusTone.OK)
                    false -> StatusChip("Не положено", StatusTone.NEUTRAL)
                    null -> if (service == null) StatusChip(
                        if (state.loading) "Проверяем" else "Нет данных", StatusTone.NEUTRAL
                    )
                }
                right?.explanation?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
                if (service != null) {
                    ServiceDetails(service, !state.loading && case?.status == "active") {
                        viewModel.cancel(service.id)
                    }
                }
            }
        }
    }
}

private fun date(value: String): String = runCatching {
    LocalDate.parse(value.take(10)).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
}.getOrDefault(value)

@Composable
private fun Ticket(state: PassengerUiState) {
    val flight = state.case?.flight
    val passenger = state.case?.passenger
    val pass = state.pass
    val origin = flight?.origin ?: pass?.origin.orEmpty()
    val destination = flight?.destination ?: pass?.destination.orEmpty()
    val name = listOf(passenger?.surname ?: pass?.surname, passenger?.givenName ?: pass?.givenName)
        .filterNotNull().joinToString(" ").trim()
    SkyPanel {
            Text("Рейс ${flight?.flightNumber ?: pass?.flightNumber}   ·   ${date(flight?.flightDate ?: pass?.flightDate.toString())}",
                style = MaterialTheme.typography.titleMedium)
            AirRoute(origin, destination)
            if (flight != null) {
                val scheduled = shortTime(flight.scheduledDeparture)
                val updated = flight.actualDeparture?.let {
                    if (it.take(10) == flight.flightDate) shortTime(it) else "${date(it)} ${shortTime(it)}"
                }
                val minutes = flight.delayMinutes
                if (minutes > 0) {
                    StatusChip("Задержка · ${Fap82Evaluator.formatMinutes(minutes)}", StatusTone.WARN)
                } else if (flight.status == "scheduled") {
                    StatusChip("По расписанию", StatusTone.OK)
                } else if (flight.status == "delayed") {
                    StatusChip("Рейс задержан", StatusTone.WARN)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("По расписанию", style = MaterialTheme.typography.bodySmall)
                        Text(scheduled, style = MaterialTheme.typography.headlineSmall)
                    }
                    if (updated != null || flight.status == "delayed") {
                        Column(Modifier.weight(1f)) {
                            Text("Новый вылет", style = MaterialTheme.typography.bodySmall)
                            Text(updated ?: "Уточняется", style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                }
            } else {
                Text("Данные из талона · Время вылета не подтверждено", style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider(color = LocalContentColor.current.copy(alpha = 0.3f))
            Text(name, style = MaterialTheme.typography.titleMedium)
            val seat = (passenger?.seat ?: pass?.seat).orEmpty().ifBlank { "—" }
            val pnr = (passenger?.pnr ?: pass?.pnr).orEmpty().ifBlank { "—" }
            Text("Место $seat   ·   Бронь $pnr", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ServiceDetails(service: ServiceDto, enabled: Boolean, onCancel: () -> Unit) {
    var confirm by remember(service.id) { mutableStateOf(false) }
    StatusChip(statusTitle(service.status), statusTone(service.status))
    service.providerName?.let { Text(it) }
    service.reference?.let { LabeledRow("Номер", it) }
    service.providerAddress?.let { LabeledRow("Адрес", it) }
    service.scheduledAt?.let { LabeledRow("Время", "${date(it)} ${shortTime(it)}") }
    service.note?.let { Text(it) }
    if (service.status == "issued" && enabled) {
        OutlinedButton(onClick = { confirm = true }) { Text("Отказаться от услуги") }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Отказаться от услуги?") },
            text = { Text(ServiceType.fromCode(service.serviceType)?.title.orEmpty()) },
            confirmButton = { TextButton({ confirm = false; onCancel() }) { Text("Отказаться") } },
            dismissButton = { TextButton({ confirm = false }) { Text("Оставить") } },
        )
    }
}

private fun ServiceType.description() = when (this) {
    ServiceType.HOTEL -> "Размещение на время ожидания вылета."
    ServiceType.TRANSFER -> "Поездка между аэропортом и гостиницей."
    ServiceType.BAGGAGE -> "Хранение вещей в аэропорту до вылета."
}

@Composable
private fun Profile(state: PassengerUiState, onClear: () -> Unit) {
    val passenger = state.case?.passenger
    val flight = state.case?.flight
    val pass = state.pass
    val names = listOfNotNull(passenger?.givenName ?: pass?.givenName,
        passenger?.surname ?: pass?.surname).filter { it.isNotBlank() }
    var confirm by remember { mutableStateOf(false) }
    SkyPanel {
        Column(Modifier.fillMaxWidth().padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
                    Text(names.joinToString("") { it.take(1) }.uppercase(),
                        style = MaterialTheme.typography.headlineMedium)
                }
            }
            Text(names.joinToString(" "), style = MaterialTheme.typography.headlineSmall)
            Text("Пассажир · ${flight?.flightNumber ?: pass?.flightNumber}")
        }
    }
    SectionCard("Данные бронирования") {
        LabeledRow("Бронь", (passenger?.pnr ?: pass?.pnr).orEmpty().ifBlank { "—" }, true)
        LabeledRow("Место", (passenger?.seat ?: pass?.seat).orEmpty().ifBlank { "—" })
        LabeledRow("Маршрут", "${flight?.origin ?: pass?.origin} → ${flight?.destination ?: pass?.destination}")
        LabeledRow("Дата вылета", date(flight?.flightDate ?: pass?.flightDate.toString()))
    }
    SectionCard("Данные на устройстве") {
        Text("Профиль и уведомления относятся только к текущему талону. После удаления талона оформленные услуги сохранятся у авиакомпании.")
        OutlinedButton({ confirm = true }, Modifier.fillMaxWidth()) { Text("Удалить талон с устройства") }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Удалить талон?") },
        text = { Text("Данные пассажира и уведомления будут очищены. Чтобы снова открыть рейс, отсканируйте талон.") },
        confirmButton = { TextButton(onClear) { Text("Удалить") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Оставить") } },
    )
}

@Composable
private fun Inbox(state: PassengerUiState, markRead: () -> Unit, navigate: (Page) -> Unit) {
    val unread = state.notices.count { it.unread }
    if (unread > 0) {
        TextButton(markRead) { Text("Отметить все как прочитанные ($unread)") }
    }
    Text("Обновления по текущему талону появляются здесь, пока приложение открыто.",
        style = MaterialTheme.typography.bodyMedium)
    state.notices.forEach { event ->
        SectionCard(event.time.format(DateTimeFormatter.ofPattern("dd.MM · HH:mm"))) {
            if (event.unread) StatusChip("Новое", StatusTone.OK)
            Text(event.title, style = MaterialTheme.typography.titleMedium)
            Text(event.detail)
            TextButton({ navigate(if (event.services) Page.SERVICES else Page.HOME) }) {
                Text(if (event.services) "К услугам" else "К рейсу")
            }
        }
    }
}
