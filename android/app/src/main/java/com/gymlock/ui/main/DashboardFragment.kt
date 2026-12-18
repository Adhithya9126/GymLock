package com.gymlock.ui.main

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.datastore.preferences.core.edit
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.gymlock.BuildConfig
import com.gymlock.R
import com.gymlock.data.api.RetrofitClient
import com.gymlock.data.api.TOKEN_KEY
import com.gymlock.data.api.dataStore
import com.gymlock.data.models.CreateOrderRequest
import com.gymlock.data.models.CreateScheduleRequest
import com.gymlock.data.models.LoginRequest
import com.gymlock.data.models.RegisterRequest
import com.gymlock.data.models.ScheduleDto
import com.gymlock.service.LockdownService
import com.razorpay.Checkout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * DashboardFragment — Auth, streak/wallet summary, schedule editor, and lockdown toggle.
 */
class DashboardFragment : Fragment() {

    private lateinit var authSection: LinearLayout
    private lateinit var dashboardSection: LinearLayout
    private lateinit var etEmail: EditText
    private lateinit var etPassword: EditText
    private lateinit var btnLogin: Button
    private lateinit var btnRegister: Button

    private lateinit var tvUserEmail: TextView
    private lateinit var tvStreak: TextView
    private lateinit var tvWalletBalance: TextView
    private lateinit var tvStatsSummary: TextView
    private lateinit var btnAddFunds: Button
    private lateinit var switchStakesMode: SwitchMaterial
    private lateinit var tvGymCoords: TextView
    private lateinit var btnPickGym: Button
    private lateinit var etGymName: EditText
    private lateinit var etLockdownTime: EditText
    private lateinit var etDeadlineTime: EditText
    private lateinit var etPenaltyAmount: EditText
    private lateinit var btnSaveSchedule: Button
    private lateinit var btnStartLockdown: Button
    private lateinit var btnStopLockdown: Button
    private lateinit var btnLogout: Button
    private lateinit var dayCheckboxes: List<CheckBox>

    private var currentSchedule: ScheduleDto? = null

    companion object {
        private val TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

        fun isValidTimeHHMM(value: String): Boolean = TIME_REGEX.matches(value.trim())
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? = inflater.inflate(R.layout.fragment_dashboard, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        authSection = view.findViewById(R.id.authSection)
        dashboardSection = view.findViewById(R.id.dashboardSection)
        etEmail = view.findViewById(R.id.etEmail)
        etPassword = view.findViewById(R.id.etPassword)
        btnLogin = view.findViewById(R.id.btnLogin)
        btnRegister = view.findViewById(R.id.btnRegister)

        tvUserEmail = view.findViewById(R.id.tvUserEmail)
        tvStreak = view.findViewById(R.id.tvStreak)
        tvWalletBalance = view.findViewById(R.id.tvWalletBalance)
        tvStatsSummary = view.findViewById(R.id.tvStatsSummary)
        btnAddFunds = view.findViewById(R.id.btnAddFunds)
        switchStakesMode = view.findViewById(R.id.switchStakesMode)
        tvGymCoords = view.findViewById(R.id.tvGymCoords)
        btnPickGym = view.findViewById(R.id.btnPickGym)
        etGymName = view.findViewById(R.id.etGymName)
        etLockdownTime = view.findViewById(R.id.etLockdownTime)
        etDeadlineTime = view.findViewById(R.id.etDeadlineTime)
        etPenaltyAmount = view.findViewById(R.id.etPenaltyAmount)
        btnSaveSchedule = view.findViewById(R.id.btnSaveSchedule)
        btnStartLockdown = view.findViewById(R.id.btnStartLockdown)
        btnStopLockdown = view.findViewById(R.id.btnStopLockdown)
        btnLogout = view.findViewById(R.id.btnLogout)
        dayCheckboxes = listOf(
            view.findViewById(R.id.cbDayMon),
            view.findViewById(R.id.cbDayTue),
            view.findViewById(R.id.cbDayWed),
            view.findViewById(R.id.cbDayThu),
            view.findViewById(R.id.cbDayFri),
            view.findViewById(R.id.cbDaySat),
            view.findViewById(R.id.cbDaySun),
        )

        btnLogin.setOnClickListener { performAuth(isRegister = false) }
        btnRegister.setOnClickListener { performAuth(isRegister = true) }
        btnAddFunds.setOnClickListener { promptTopUpAmount() }
        btnPickGym.setOnClickListener { (activity as? MainActivity)?.navigateToMap() }
        btnSaveSchedule.setOnClickListener { saveSchedule() }
        btnStartLockdown.setOnClickListener { startLockdown() }
        btnStopLockdown.setOnClickListener { stopLockdown() }
        btnLogout.setOnClickListener { logout() }

        switchStakesMode.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!buttonView.isPressed) return@setOnCheckedChangeListener
            updateTier(if (isChecked) "stakes" else "free")
        }

        refreshState()
    }

    override fun onResume() {
        super.onResume()
        updateSelectedGymLabel()
    }

    private fun updateSelectedGymLabel() {
        val main = activity as? MainActivity ?: return
        val lat = main.selectedGymLat ?: currentSchedule?.gymLat
        val lng = main.selectedGymLng ?: currentSchedule?.gymLng
        tvGymCoords.text = if (lat != null && lng != null) {
            "Gym: %.5f, %.5f".format(lat, lng)
        } else {
            "Gym location not set"
        }
    }

    fun reloadDashboard() {
        refreshState()
    }

    private fun refreshState() {
        val ctx = context ?: return
        lifecycleScope.launch {
            val token = ctx.dataStore.data.first()[TOKEN_KEY]
            if (token.isNullOrBlank()) {
                authSection.visibility = View.VISIBLE
                dashboardSection.visibility = View.GONE
                return@launch
            }

            authSection.visibility = View.GONE
            dashboardSection.visibility = View.VISIBLE

            val api = RetrofitClient.create(ctx)
            try {
                val meResp = api.getMe()
                if (meResp.isSuccessful) {
                    val user = meResp.body()?.user
                    if (user != null) {
                        tvUserEmail.text = user.email
                        tvStreak.text = "${user.streak}d"
                        tvWalletBalance.text = "₹%.2f".format(user.walletBalance)
                        switchStakesMode.isChecked = user.tier == "stakes"
                    }
                } else if (meResp.code() == 401) {
                    logout()
                    return@launch
                }

                val schedResp = api.getSchedules()
                if (schedResp.isSuccessful) {
                    val schedule = schedResp.body()?.firstOrNull()
                    currentSchedule = schedule
                    if (schedule != null) {
                        (activity as? MainActivity)?.let { main ->
                            main.activeScheduleId = schedule.id
                            if (main.selectedGymLat == null) main.selectedGymLat = schedule.gymLat
                            if (main.selectedGymLng == null) main.selectedGymLng = schedule.gymLng
                        }
                        etGymName.setText(schedule.gymName ?: "")
                        etLockdownTime.setText(schedule.lockdownTime)
                        etDeadlineTime.setText(schedule.deadlineTime)
                        etPenaltyAmount.setText(schedule.penaltyAmount.toString())
                        dayCheckboxes.forEachIndexed { idx, cb ->
                            cb.isChecked = idx in schedule.activeDays
                        }

                        val blResp = api.getBlacklist(schedule.id)
                        if (blResp.isSuccessful) {
                            (activity as? MainActivity)?.activeBlockedPackages =
                                blResp.body()?.map { it.packageName } ?: emptyList()
                        }
                    }
                    updateSelectedGymLabel()
                }
                val statsResp = api.getStats()
                if (statsResp.isSuccessful) {
                    val stats = statsResp.body()
                    if (stats != null) {
                        tvStatsSummary.text =
                            "Check-ins: %d · Bypasses: %d · Penalties: ₹%.2f".format(
                                stats.validCheckins,
                                stats.totalBypasses,
                                stats.totalPenaltiesInr,
                            )
                    }
                }
                syncFcmTokenIfConfigured()
            } catch (e: Exception) {
                toast("Backend unreachable: ${e.message}")
            }
        }
    }

    private fun syncFcmTokenIfConfigured() {
        val ctx = context ?: return
        try {
            if (FirebaseApp.getApps(ctx).isEmpty()) return
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (token.isNullOrBlank()) return@addOnSuccessListener
                lifecycleScope.launch {
                    try {
                        RetrofitClient.create(ctx).updateFcmToken(mapOf("fcm_token" to token))
                    } catch (_: Exception) { }
                }
            }
        } catch (_: Exception) { }
    }

    private fun performAuth(isRegister: Boolean) {
        val ctx = context ?: return
        val email = etEmail.text.toString().trim()
        val password = etPassword.text.toString()
        if (email.isBlank() || password.length < 8) {
            toast("Enter a valid email and 8+ character password")
            return
        }

        lifecycleScope.launch {
            try {
                val api = RetrofitClient.create(ctx)
                val resp = if (isRegister) {
                    api.register(RegisterRequest(email, password))
                } else {
                    api.login(LoginRequest(email, password))
                }
                if (resp.isSuccessful) {
                    val body = resp.body() ?: return@launch
                    ctx.dataStore.edit { prefs -> prefs[TOKEN_KEY] = body.token }
                    refreshState()
                } else {
                    toast("Auth failed (${resp.code()})")
                }
            } catch (e: Exception) {
                toast("Network error: ${e.message}")
            }
        }
    }

    private fun updateTier(tier: String) {
        val ctx = context ?: return
        lifecycleScope.launch {
            try {
                val resp = RetrofitClient.create(ctx).updateTier(mapOf("tier" to tier))
                if (resp.isSuccessful) {
                    toast("Mode updated to $tier")
                } else {
                    toast("Failed to update mode")
                }
            } catch (e: Exception) {
                toast("Error: ${e.message}")
            }
        }
    }

    private fun saveSchedule() {
        val ctx = context ?: return
        val main = activity as? MainActivity ?: return
        val lat = main.selectedGymLat
        val lng = main.selectedGymLng
        if (lat == null || lng == null) {
            toast("Select your gym on the Gym Map tab first")
            return
        }

        val lockdown = etLockdownTime.text.toString().trim().ifBlank { "05:45" }
        val deadline = etDeadlineTime.text.toString().trim().ifBlank { "06:00" }
        if (!isValidTimeHHMM(lockdown) || !isValidTimeHHMM(deadline) || lockdown >= deadline) {
            toast("Enter valid HH:MM times with lockdown earlier than deadline")
            return
        }
        val penalty = etPenaltyAmount.text.toString().trim().toDoubleOrNull() ?: 0.0
        val gymName = etGymName.text.toString().trim().ifBlank { "My Gym" }

        val activeDays = dayCheckboxes.mapIndexedNotNull { idx, cb ->
            if (cb.isChecked) idx else null
        }
        if (activeDays.isEmpty()) {
            toast("Select at least one workout day")
            return
        }

        val req = CreateScheduleRequest(
            gymName = gymName,
            gymLat = lat,
            gymLng = lng,
            activeDays = activeDays,
            lockdownTime = lockdown,
            deadlineTime = deadline,
            penaltyAmount = penalty,
        )

        lifecycleScope.launch {
            try {
                val api = RetrofitClient.create(ctx)
                val existingId = currentSchedule?.id
                val resp = if (existingId != null) {
                    api.updateSchedule(existingId, req)
                } else {
                    api.createSchedule(req)
                }
                if (resp.isSuccessful) {
                    val saved = resp.body()
                    currentSchedule = saved
                    if (saved != null) main.activeScheduleId = saved.id
                    toast("Schedule saved")
                } else {
                    toast("Save failed (${resp.code()})")
                }
            } catch (e: Exception) {
                toast("Error: ${e.message}")
            }
        }
    }

    private fun startLockdown() {
        val ctx = context ?: return
        val main = activity as? MainActivity ?: return
        val schedule = currentSchedule
        if (schedule == null) {
            toast("Create and save a schedule first")
            return
        }

        val intent = Intent(ctx, LockdownService::class.java).apply {
            putExtra(LockdownService.EXTRA_SCHEDULE_ID, schedule.id)
            putExtra(LockdownService.EXTRA_GYM_LAT, schedule.gymLat)
            putExtra(LockdownService.EXTRA_GYM_LNG, schedule.gymLng)
            putExtra(LockdownService.EXTRA_DEADLINE, schedule.deadlineTime)
            putStringArrayListExtra(
                LockdownService.EXTRA_PACKAGES,
                ArrayList(main.activeBlockedPackages)
            )
        }
        ctx.startForegroundService(intent)
        toast("Lockdown started")
    }

    private fun stopLockdown() {
        val ctx = context ?: return
        val intent = Intent(ctx, LockdownService::class.java).apply {
            action = LockdownService.ACTION_STOP
        }
        ctx.startService(intent)
        toast("Lockdown stopped")
    }

    private fun logout() {
        val ctx = context ?: return
        lifecycleScope.launch {
            ctx.dataStore.edit { it.remove(TOKEN_KEY) }
            currentSchedule = null
            (activity as? MainActivity)?.activeScheduleId = -1
            refreshState()
        }
    }

    private fun promptTopUpAmount() {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            hint = "Amount in INR (e.g. 500)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        AlertDialog.Builder(ctx)
            .setTitle("Add Funds to Wallet")
            .setView(input)
            .setPositiveButton("Continue") { _, _ ->
                val amount = input.text.toString().trim().toDoubleOrNull()
                if (amount == null || amount < 1.0) {
                    toast("Enter an amount of at least ₹1")
                } else {
                    startRazorpayTopUp(amount)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startRazorpayTopUp(amountInr: Double) {
        val ctx = context ?: return
        val act = activity as? MainActivity ?: return
        if (BuildConfig.RAZORPAY_KEY_ID.isBlank()) {
            toast("Set RAZORPAY_KEY_ID in local.properties to enable checkout")
            return
        }

        lifecycleScope.launch {
            try {
                val orderResp = RetrofitClient.create(ctx).createOrder(CreateOrderRequest(amountInr))
                if (!orderResp.isSuccessful) {
                    toast("Order creation failed (${orderResp.code()})")
                    return@launch
                }
                val order = orderResp.body() ?: return@launch
                act.pendingTopUpAmountInr = amountInr

                val checkout = Checkout()
                checkout.setKeyID(BuildConfig.RAZORPAY_KEY_ID)
                val options = JSONObject().apply {
                    put("name", "GymLock")
                    put("description", "Stakes Mode Wallet Top-Up")
                    put("order_id", order.orderId)
                    put("currency", order.currency)
                    put("amount", order.amount)
                }
                checkout.open(act, options)
            } catch (e: Exception) {
                toast("Checkout error: ${e.message}")
            }
        }
    }

    private fun toast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }
}
