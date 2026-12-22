package ru.skycare.app.ui.scan

import ru.skycare.app.core.BcbpParser
import ru.skycare.app.core.BoardingPass
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.skycare.app.data.AppContainer
import ru.skycare.app.data.api.ApiErrorDto
import ru.skycare.app.data.api.ApiException
import ru.skycare.app.data.api.CaseDto
import ru.skycare.app.BuildConfig
import ru.skycare.app.data.api.BookingRequest
import ru.skycare.app.data.api.LoginRequest
import ru.skycare.app.data.api.ScanRequest
import ru.skycare.app.data.api.SkyCareApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

data class PassengerUiState(
    val barcode: String = "",
    val pass: BoardingPass? = null,
    val needsLogin: Boolean = false,
    val loading: Boolean = false,
    val case: CaseDto? = null,
    val notices: List<PassengerNotice> = emptyList(),
    val error: ApiErrorDto? = null,
)

class PassengerViewModel(
    private val api: SkyCareApi = AppContainer.api,
    private val demoPassword: String = BuildConfig.TERMINAL_PASSWORD,
) : ViewModel() {
    private var pendingBooking: BookingRequest? = null
    private var terminal: String? = null
    private var request: Job? = null
    private val _state = MutableStateFlow(PassengerUiState())
    val state: StateFlow<PassengerUiState> = _state.asStateFlow()

    fun onBarcodeChange(value: String) {
        if (!_state.value.loading) _state.update { it.copy(barcode = value, error = null) }
    }

    fun scan() = scanRaw(_state.value.barcode)

    fun scanRaw(raw: String) {
        if (_state.value.loading || _state.value.case != null) return
        when (val parsed = BcbpParser.parse(raw)) {
            is BcbpParser.Result.Error -> _state.update {
                it.copy(error = ApiErrorDto(parsed.code, parsed.message))
            }
            is BcbpParser.Result.Ok -> {
                val pass = parsed.pass
                _state.value = PassengerUiState(pass = pass, notices = listOf(
                    PassengerNotice("Талон добавлен", "${pass.flightNumber} · ${pass.origin} → ${pass.destination}")
                ))
                pendingBooking = null
                call { lookup() }
            }
        }
    }

    fun findBooking(pnr: String, surname: String) {
        if (state.value.loading || state.value.case != null || pnr.isBlank() || surname.isBlank()) return
        pendingBooking = BookingRequest(pnr.trim().uppercase(), surname.trim().uppercase())
        _state.value = PassengerUiState()
        call { lookup() }
    }

    private suspend fun authorize(login: String, password: String): String {
        if (password.isBlank()) throw ApiException.of(401, "LOGIN_REQUIRED", "Требуется вход")
        val auth = api.login(LoginRequest(login.trim(), password))
        if (auth.role != "passenger_terminal" || auth.accessToken.isBlank()) {
            throw ApiException.of(403, "FORBIDDEN", "Требуется пассажирский доступ")
        }
        return "Bearer " + auth.accessToken.removePrefix("Bearer ")
    }

    private suspend fun lookup(): CaseDto {
        val booking = pendingBooking
        val pass = state.value.pass
        suspend fun send(token: String): CaseDto = if (booking != null) {
            api.booking(booking, token)
        } else {
            api.scan(ScanRequest(requireNotNull(pass).raw), token)
        }
        val token = terminal ?: authorize("terminal", demoPassword).also { terminal = it }
        return try {
            send(token)
        } catch (e: Exception) {
            if (e is CancellationException || ApiException.from(e).status != 401 || demoPassword.isBlank()) throw e
            terminal = authorize("terminal", demoPassword)
            send(requireNotNull(terminal))
        }
    }

    fun login(login: String, password: String) {
        if (!state.value.needsLogin) return
        call {
            terminal = authorize(login, password)
            lookup()
        }
    }

    fun issueAll() {
        val case = state.value.case ?: return
        if (case.canIssue()) call { api.issueAll(bearer(case), case.id) }
    }

    fun cancel(serviceId: String) {
        val case = state.value.case ?: return
        if (case.status == "active") call { api.cancelService(bearer(case), case.id, serviceId) }
    }

    fun refresh() {
        val case = state.value.case
        if (case == null) {
            state.value.pass?.let { pass ->
                pendingBooking = null
                call { lookup() }
            }
            return
        }
        call { api.case(bearer(case), case.id) }
    }

    fun markRead() = _state.update { state ->
        state.copy(notices = state.notices.map { it.copy(unread = false) })
    }

    fun reset() {
        terminal = null
        pendingBooking = null
        request?.cancel()
        _state.value = PassengerUiState()
    }

    private fun bearer(case: CaseDto) = "Bearer ${case.caseToken}"

    private fun call(block: suspend () -> CaseDto) {
        if (state.value.loading) return
        _state.update { it.copy(loading = true, error = null) }
        request = viewModelScope.launch {
            try {
                val response = block()
                pendingBooking = null
                val old = state.value.case
                val token = response.caseToken?.takeIf { it.isNotBlank() }
                    ?: old?.takeIf { it.id == response.id }?.caseToken
                    ?: throw ApiException.of(502, "NO_TOKEN", "Сервер не выдал доступ к рейсу. Повторите проверку.")
                val result = response.copy(caseToken = token)
                _state.update { current ->
                    val events = result.changesSince(current.case)
                    PassengerUiState(case = result, notices = (events + current.notices).take(50))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = ApiException.from(e)
                if (failure.status in listOf(401, 403) && state.value.case == null) {
                    terminal = null
                    _state.update { it.copy(loading = false, needsLogin = true,
                        error = if (it.needsLogin || demoPassword.isNotBlank()) failure.error else null) }
                } else if (failure.status == 401 || failure.status == 410 || failure.error.code == "CASE_EXPIRED") {
                    terminal = null
                    _state.value = PassengerUiState(error = failure.error)
                } else {
                    val message = if (failure.error.code == "HTTP_404") {
                        ApiErrorDto("HTTP_404", "Проверка услуг пока недоступна. Попробуйте позже.")
                    } else failure.error
                    _state.update { it.copy(loading = false, error = message, needsLogin = false) }
                }
            }
        }
    }
}

internal fun CaseDto.canIssue() = status == "active" && entitlements.any { right ->
    right.entitled && services.none { it.serviceType == right.serviceType && it.status != "cancelled" }
}
