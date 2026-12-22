package ru.skycare.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import ru.skycare.app.core.BcbpParser
import ru.skycare.app.data.api.*
import ru.skycare.app.ui.scan.*
import java.io.IOException
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class PassengerTest {
    private val today = LocalDate.now()
    private val barcode = BcbpParser.build(
        surname = "TEST", givenName = "NAME", pnr = "ABC123", origin = "LED",
        destination = "SVO", carrier = "SU", flightNumber = 123, flightDate = today,
        seat = "12A", sequence = 1,
    )
    private val result = CaseDto(
        "1", "secret", "active", PassengerDto("TEST", "NAME", "ABC123", "12A"),
        FlightDto("2", "SU", "SU123", today.toString(), "LED", "SVO", "${today}T10:00", status = "delayed"),
        200, "day", "v1", listOf("hotel","transfer","baggage").map {
            EntitlementDto(it, it == "baggage", 200, 0, "day", "test", "")
        }, emptyList(), "", "",
    )

    private var offline = false
    private var protectedScan = false
    private var role = "passenger_terminal"
    private var scans = 0
    private val api = object : SkyCareApi {
        override suspend fun login(credentials: LoginRequest) = LoginResponse("test", role)
        override suspend fun booking(body: BookingRequest, authorization: String): CaseDto {
            assertEquals("Bearer test", authorization)
            assertEquals(BookingRequest("ABC123", "TEST"), body)
            return result
        }
        override suspend fun scan(body: ScanRequest, authorization: String): CaseDto {
            if (protectedScan && authorization != "Bearer test") throw ApiException.of(401, "AUTH", "Войдите")
            scans++
            assertEquals(barcode, body.barcode)
            if (offline) throw IOException()
            return result
        }
        override suspend fun case(caseBearer: String, caseId: String): CaseDto {
            assertEquals("Bearer secret", caseBearer)
            assertEquals("1", caseId)
            return result.copy(caseToken = null)
        }
        override suspend fun issueAll(caseBearer: String, caseId: String) =
            case(caseBearer, caseId).copy(services = listOf(ServiceDto("3","1","baggage","issued")))
        override suspend fun cancelService(caseBearer: String, caseId: String, serviceId: String) =
            case(caseBearer, caseId).copy(services = listOf(ServiceDto(serviceId,"1","baggage","cancelled")))
    }
    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun cleanup() = Dispatchers.resetMain()

    @Test fun invalidCodeStaysLocal() {
        val vm = PassengerViewModel(api, "test")
        vm.scanRaw("abc")
        assertNotNull(vm.state.value.error)
        assertEquals(0, scans)
    }

    @Test fun retryAndClear() {
        val vm = PassengerViewModel(api, "test")
        offline = true
        vm.scanRaw(barcode)
        assertEquals("SU123", vm.state.value.pass?.flightNumber)
        assertNull(vm.state.value.case)
        assertNotNull(vm.state.value.error)
        offline = false
        vm.refresh()
        assertEquals(result, vm.state.value.case)
        assertNull(vm.state.value.pass)
        assertNull(vm.state.value.error)
        vm.reset()
        assertEquals(PassengerUiState(), vm.state.value)
    }

    @Test fun onlyAvailableServicesCanBeIssued() {
        val vm = PassengerViewModel(api, "test")
        vm.scanRaw(barcode)
        assertTrue(vm.state.value.case!!.canIssue())
        vm.issueAll()
        assertFalse(vm.state.value.case!!.canIssue())
        vm.cancel("3")
        assertTrue(vm.state.value.case!!.canIssue())
        assertFalse(result.copy(status = "closed").canIssue())
        assertFalse(result.copy(entitlements = emptyList()).canIssue())
    }

    @Test fun inboxTracksChangesAndResetsWithTicket() {
        val vm = PassengerViewModel(api, "test")
        vm.scanRaw(barcode)
        assertEquals(2, vm.state.value.notices.size)
        vm.markRead()
        vm.refresh()
        assertTrue(vm.state.value.notices.none { it.unread })
        vm.issueAll()
        assertEquals(1, vm.state.value.notices.count { it.unread })
        assertTrue(vm.state.value.notices.first().services)
        vm.cancel("3")
        assertEquals(2, vm.state.value.notices.count { it.unread })
        vm.reset()
        assertTrue(vm.state.value.notices.isEmpty())
    }

    @Test fun flightChangeOnlyAppearsOnce() {
        val later = result.copy(flight = result.flight.copy(actualDeparture = "${today}T14:30:00"))
        assertTrue(later.changesSince(result).single().detail.contains("14:30"))
        assertTrue(later.changesSince(later).isEmpty())
    }

    @Test fun loginAndMissingTokenOnRefresh() {
        protectedScan = true
        val vm = PassengerViewModel(api, "")
        vm.scanRaw(barcode)
        assertTrue(vm.state.value.needsLogin)
        role = "admin"
        vm.login("test","test")
        assertNull(vm.state.value.case)
        role = "passenger_terminal"
        vm.login("test","test")
        vm.refresh()
        assertEquals("secret", vm.state.value.case?.caseToken)
        vm.reset()
        vm.scanRaw(barcode)
        assertTrue(vm.state.value.needsLogin)
    }

    @Test fun nullableCaseTokenFromJson() {
        val json = RetrofitFactory.json
        val encoded = json.encodeToString(CaseDto.serializer(), result)
        assertNull(json.decodeFromString(CaseDto.serializer(),
            encoded.replace("\"secret\"", "null")).caseToken)
    }

    @Test fun terminalLoginBeforeScanAndBooking() {
        protectedScan = true
        val vm = PassengerViewModel(api, "test")
        vm.scanRaw(barcode)
        assertEquals(result,vm.state.value.case)
        vm.reset()
        vm.findBooking(" abc123 ", " test ")
        assertEquals(result,vm.state.value.case)
        assertFalse(vm.state.value.needsLogin)
    }

    @Test fun bookingUsesSnakeCase() {
        val body = RetrofitFactory.json.encodeToString(BookingRequest.serializer(), BookingRequest("ABC123","TEST"))
        assertTrue(body.contains("last_name"))
    }
}
