package ru.skycare.app.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Единый набор схем запросов и ответов SkyCare API.
 * Имена полей — snake_case: ровно то, что отдаёт и принимает бэкенд.
 * На Spring это означает `spring.jackson.property-naming-strategy: SNAKE_CASE`,
 * иначе Jackson отдаст camelCase и половина полей придёт пустой.
 * Даты и время — строки ISO-8601 без зоны (местное время аэропорта): 2026-10-20T14:30:00.
 */

// --- Служебное ---------------------------------------------------------------

@Serializable
data class ApiErrorDto(
    val code: String,
    val message: String,
)

@Serializable
data class ErrorEnvelope(val error: ApiErrorDto)

// --- Рейсы -------------------------------------------------------------------

@Serializable
data class FlightDto(
    val id: String,
    val carrier: String,
    @SerialName("flight_number") val flightNumber: String,
    @SerialName("flight_date") val flightDate: String,
    val origin: String,
    val destination: String,
    @SerialName("scheduled_departure") val scheduledDeparture: String,
    @SerialName("actual_departure") val actualDeparture: String? = null,
    @SerialName("delay_minutes") val delayMinutes: Int = 0,
    val status: String,
    @SerialName("delay_source") val delaySource: String? = null,
    @SerialName("cases_count") val casesCount: Int = 0,
)

// --- Посадочный талон и обращение пассажира ----------------------------------

@Serializable
data class PassengerDto(
    val surname: String,
    @SerialName("given_name") val givenName: String,
    val pnr: String,
    val seat: String,
)

@Serializable
data class ScanRequest(
    val barcode: String,
    @SerialName("device_id") val deviceId: String? = null,
)

@Serializable
data class EntitlementDto(
    @SerialName("service_type") val serviceType: String,
    val entitled: Boolean,
    @SerialName("wait_minutes") val waitMinutes: Int,
    @SerialName("threshold_minutes") val thresholdMinutes: Int,
    @SerialName("day_part") val dayPart: String,
    @SerialName("reason_code") val reasonCode: String,
    val explanation: String,
)

/**
 * Статусы услуги:
 * issued — назначена, ждёт предъявления посадочного;
 * redeemed — использована (заселение, посадка в трансфер, приём багажа);
 * completed — закрыта (выезд, высадка, выдача багажа);
 * cancelled — снята (например, задержка сократилась);
 * manual_required — автоматически выдать не удалось, нужен сотрудник авиакомпании.
 */
@Serializable
data class ServiceDto(
    val id: String,
    @SerialName("case_id") val caseId: String,
    @SerialName("service_type") val serviceType: String,
    val status: String,
    @SerialName("provider_id") val providerId: String? = null,
    @SerialName("provider_name") val providerName: String? = null,
    @SerialName("provider_address") val providerAddress: String? = null,
    @SerialName("reference") val reference: String? = null,
    @SerialName("scheduled_at") val scheduledAt: String? = null,
    @SerialName("issued_at") val issuedAt: String? = null,
    @SerialName("redeemed_at") val redeemedAt: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("reason_code") val reasonCode: String? = null,
    val note: String? = null,
)

@Serializable
data class CaseDto(
    val id: String,
    @SerialName("case_token") val caseToken: String? = null,
    val status: String,
    val passenger: PassengerDto,
    val flight: FlightDto,
    @SerialName("wait_minutes") val waitMinutes: Int,
    @SerialName("day_part") val dayPart: String,
    @SerialName("rules_version") val rulesVersion: String,
    val entitlements: List<EntitlementDto>,
    val services: List<ServiceDto>,
    @SerialName("created_at") val createdAt: String,
    @SerialName("expires_at") val expiresAt: String,
)


@Serializable
data class LoginRequest(val login: String, val password: String)

@Serializable
data class LoginResponse(@SerialName("access_token") val accessToken: String, val role: String)

@Serializable
data class BookingRequest(val pnr: String, @SerialName("last_name") val lastName: String)
