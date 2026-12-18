package com.gymlock.data.models

import com.google.gson.annotations.SerializedName

// ─────────────────────────────────────────────────────────────────────────────
// Auth
// ─────────────────────────────────────────────────────────────────────────────
data class LoginRequest(val email: String, val password: String)
data class RegisterRequest(val email: String, val password: String)
data class AuthResponse(
    val token: String,
    val user: UserDto,
)

data class UserResponse(
    val user: UserDto,
)

data class UserDto(
    val id: Int,
    val email: String,
    val tier: String,            // "free" | "stakes"
    @SerializedName("wallet_balance") val walletBalance: Double,
    val streak: Int,
)

// ─────────────────────────────────────────────────────────────────────────────
// Schedule
// ─────────────────────────────────────────────────────────────────────────────
data class ScheduleDto(
    val id: Int,
    @SerializedName("gym_name") val gymName: String?,
    @SerializedName("gym_lat") val gymLat: Double,
    @SerializedName("gym_lng") val gymLng: Double,
    @SerializedName("active_days") val activeDays: List<Int>,   // 0=Mon…6=Sun
    @SerializedName("lockdown_time") val lockdownTime: String,  // "HH:MM"
    @SerializedName("deadline_time") val deadlineTime: String,  // "HH:MM"
    @SerializedName("penalty_amount") val penaltyAmount: Double,
    @SerializedName("is_active") val isActive: Boolean,
)

data class CreateScheduleRequest(
    @SerializedName("gym_name") val gymName: String?,
    @SerializedName("gym_lat") val gymLat: Double,
    @SerializedName("gym_lng") val gymLng: Double,
    @SerializedName("active_days") val activeDays: List<Int>,
    @SerializedName("lockdown_time") val lockdownTime: String,
    @SerializedName("deadline_time") val deadlineTime: String,
    @SerializedName("penalty_amount") val penaltyAmount: Double = 0.0,
)

// ─────────────────────────────────────────────────────────────────────────────
// Blacklist
// ─────────────────────────────────────────────────────────────────────────────
data class AppBlacklistItemDto(
    val id: Int,
    @SerializedName("package_name") val packageName: String,
    @SerializedName("app_label") val appLabel: String?,
)

data class SetBlacklistRequest(val apps: List<BlacklistAppInput>)
data class BlacklistAppInput(
    @SerializedName("package_name") val packageName: String,
    @SerializedName("app_label") val appLabel: String?,
)

// ─────────────────────────────────────────────────────────────────────────────
// Tracking
// ─────────────────────────────────────────────────────────────────────────────
data class CheckInRequest(
    val lat: Double,
    val lng: Double,
    @SerializedName("is_mock") val isMock: Boolean,
    @SerializedName("schedule_id") val scheduleId: Int,
)

data class CheckInResponse(
    val id: Int,
    @SerializedName("checked_in_at") val checkedInAt: String,
    @SerializedName("is_mock") val isMock: Boolean,
    @SerializedName("session_date") val sessionDate: String,
)

data class BypassRequest(@SerializedName("schedule_id") val scheduleId: Int)

data class BypassEventDto(
    val id: Int,
    @SerializedName("schedule_id") val scheduleId: Int,
    @SerializedName("used_at") val usedAt: String,
    @SerializedName("session_date") val sessionDate: String,
)

data class PenaltyDto(
    val id: Int,
    @SerializedName("session_date") val sessionDate: String,
    @SerializedName("amount_deducted") val amountDeducted: Double,
    @SerializedName("platform_cut") val platformCut: Double,
    @SerializedName("charity_cut") val charityCut: Double,
    val reason: String,
    @SerializedName("created_at") val createdAt: String,
)

data class PenaltiesResponse(val penalties: List<PenaltyDto>)

data class StatsResponse(
    val streak: Int,
    val tier: String,
    @SerializedName("wallet_balance") val walletBalance: Double,
    @SerializedName("active_schedules") val activeSchedules: Int,
    @SerializedName("valid_checkins") val validCheckins: Int,
    @SerializedName("mock_attempts") val mockAttempts: Int,
    @SerializedName("total_bypasses") val totalBypasses: Int,
    @SerializedName("total_penalties_inr") val totalPenaltiesInr: Double,
)

// ─────────────────────────────────────────────────────────────────────────────
// Wallet
// ─────────────────────────────────────────────────────────────────────────────
data class WalletBalanceResponse(
    val balance: Double,
    val transactions: List<WalletTransactionDto>,
)

data class WalletTransactionDto(
    val id: Int,
    val amount: Double,
    val type: String,
    @SerializedName("razorpay_order_id") val razorpayOrderId: String?,
    val notes: String?,
    @SerializedName("created_at") val createdAt: String,
)

data class CreateOrderRequest(val amount: Double)
data class CreateOrderResponse(
    @SerializedName("order_id") val orderId: String,
    val amount: Int,
    val currency: String,
)

data class VerifyPaymentRequest(
    @SerializedName("razorpay_order_id") val razorpayOrderId: String,
    @SerializedName("razorpay_payment_id") val razorpayPaymentId: String,
    @SerializedName("razorpay_signature") val razorpaySignature: String,
    @SerializedName("amount_inr") val amountInr: Double,
)

// ─────────────────────────────────────────────────────────────────────────────
// Generic
// ─────────────────────────────────────────────────────────────────────────────
data class VerifyPaymentResponse(
    val message: String,
    @SerializedName("new_balance") val newBalance: Double?,
)

data class MessageResponse(val message: String)
data class ErrorResponse(val error: String)
