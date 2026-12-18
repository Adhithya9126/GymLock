package com.gymlock.data.api

import com.gymlock.data.models.*
import retrofit2.Response
import retrofit2.http.*

interface GymLockApiService {

    // ── Auth ─────────────────────────────────────────────────────────────────

    @POST("auth/register")
    suspend fun register(@Body request: RegisterRequest): Response<AuthResponse>

    @POST("auth/login")
    suspend fun login(@Body request: LoginRequest): Response<AuthResponse>

    @GET("auth/me")
    suspend fun getMe(): Response<UserResponse>

    @PUT("auth/fcm_token")
    suspend fun updateFcmToken(@Body body: Map<String, String>): Response<MessageResponse>

    @PUT("auth/tier")
    suspend fun updateTier(@Body body: Map<String, String>): Response<MessageResponse>

    // ── Schedules ─────────────────────────────────────────────────────────────

    @GET("schedules")
    suspend fun getSchedules(): Response<List<ScheduleDto>>

    @POST("schedules")
    suspend fun createSchedule(@Body request: CreateScheduleRequest): Response<ScheduleDto>

    @PUT("schedules/{id}")
    suspend fun updateSchedule(
        @Path("id") scheduleId: Int,
        @Body request: CreateScheduleRequest,
    ): Response<ScheduleDto>

    @DELETE("schedules/{id}")
    suspend fun deleteSchedule(@Path("id") scheduleId: Int): Response<MessageResponse>

    // ── Blacklist ─────────────────────────────────────────────────────────────

    @GET("schedules/{id}/blacklist")
    suspend fun getBlacklist(@Path("id") scheduleId: Int): Response<List<AppBlacklistItemDto>>

    @POST("schedules/{id}/blacklist")
    suspend fun setBlacklist(
        @Path("id") scheduleId: Int,
        @Body request: SetBlacklistRequest,
    ): Response<List<AppBlacklistItemDto>>

    // ── Tracking ──────────────────────────────────────────────────────────────

    @POST("checkin")
    suspend fun checkIn(@Body request: CheckInRequest): Response<CheckInResponse>

    @POST("bypass_used")
    suspend fun bypassUsed(@Body request: BypassRequest): Response<MessageResponse>

    @GET("checkins")
    suspend fun getCheckins(): Response<List<CheckInResponse>>

    @GET("bypasses")
    suspend fun getBypasses(): Response<List<BypassEventDto>>

    @GET("stats")
    suspend fun getStats(): Response<StatsResponse>

    // ── Wallet ────────────────────────────────────────────────────────────────

    @GET("wallet/balance")
    suspend fun getWalletBalance(): Response<WalletBalanceResponse>

    @GET("wallet/penalties")
    suspend fun getPenalties(): Response<PenaltiesResponse>

    @POST("wallet/create_order")
    suspend fun createOrder(@Body request: CreateOrderRequest): Response<CreateOrderResponse>

    @POST("wallet/verify_payment")
    suspend fun verifyPayment(@Body request: VerifyPaymentRequest): Response<VerifyPaymentResponse>
}
