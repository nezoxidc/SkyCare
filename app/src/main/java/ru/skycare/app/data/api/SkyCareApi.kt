package ru.skycare.app.data.api

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

interface SkyCareApi {
    @POST("api/v1/auth/login")
    suspend fun login(@Body credentials: LoginRequest): LoginResponse

    @POST("api/v1/scan")
    suspend fun scan(@Body body: ScanRequest, @Header("Authorization") authorization: String): CaseDto

    @POST("api/v1/scan/booking")
    suspend fun booking(@Body body: BookingRequest, @Header("Authorization") authorization: String): CaseDto

    @GET("api/v1/cases/{case_id}")
    suspend fun case(
        @Header("Authorization") caseBearer: String,
        @Path("case_id") caseId: String,
    ): CaseDto

    /** Выдать всё положенное одним действием — сценарий «один скан закрывает всё». */
    @POST("api/v1/cases/{case_id}/services/issue-all")
    suspend fun issueAll(
        @Header("Authorization") caseBearer: String,
        @Path("case_id") caseId: String,
    ): CaseDto

    @DELETE("api/v1/cases/{case_id}/services/{service_id}")
    suspend fun cancelService(
        @Header("Authorization") caseBearer: String,
        @Path("case_id") caseId: String,
        @Path("service_id") serviceId: String,
    ): CaseDto
}
