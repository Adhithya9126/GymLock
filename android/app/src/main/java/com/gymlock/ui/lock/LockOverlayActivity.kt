package com.gymlock.ui.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.OnMapReadyCallback
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CircleOptions
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.android.gms.maps.model.MarkerOptions
import com.gymlock.R
import com.gymlock.data.api.RetrofitClient
import com.gymlock.data.models.BypassRequest
import com.gymlock.service.LocationService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * LockOverlayActivity — Un-dismissable, full-screen overlay drawn over blocked apps.
 *
 * Features:
 *  - Dark, cinematic UI with red alert framing
 *  - Live Google Map showing user's position moving toward the gym geofence
 *  - Countdown timer to deadline
 *  - 60-second hold button: must be held CONTINUOUSLY for exactly 60,000ms.
 *    Any ACTION_UP or ACTION_CANCEL resets the hold timer to 0.
 *  - On successful 60s hold: overlay dismissed + /api/bypass_used POST
 */
class LockOverlayActivity : AppCompatActivity(), OnMapReadyCallback {

    private val tag = "LockOverlay"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // UI
    private lateinit var tvBlockedApp: TextView
    private lateinit var tvCountdown: TextView
    private lateinit var tvHoldProgress: TextView
    private lateinit var holdButton: HoldButtonView
    private lateinit var tvHoldInstruction: TextView
    private var googleMap: GoogleMap? = null

    // Hold button state — the core anti-cheat mechanic
    private var holdStartTime: Long = 0L
    private val holdRequiredMs = 60_000L   // exactly 60 seconds
    private val holdUpdateHandler = Handler(Looper.getMainLooper())
    private var userMarker: com.google.android.gms.maps.model.Marker? = null
    private var gymMarker: com.google.android.gms.maps.model.Marker? = null

    // Data from extras
    private var blockedPackage: String = ""
    private var scheduleId: Int = -1
    private var gymLat: Double = 0.0
    private var gymLng: Double = 0.0
    private var deadlineTimeStr: String = ""

    // Deadline countdown
    private var deadlineCountDown: CountDownTimer? = null

    companion object {
        const val EXTRA_BLOCKED_PACKAGE = "blocked_package"
        const val EXTRA_SCHEDULE_ID = "schedule_id"
        const val EXTRA_GYM_LAT = "gym_lat"
        const val EXTRA_GYM_LNG = "gym_lng"
        const val EXTRA_DEADLINE = "deadline"

        fun formatRemainingTime(millisUntilFinished: Long): String {
            val safeMillis = millisUntilFinished.coerceAtLeast(0L)
            val totalHours = TimeUnit.MILLISECONDS.toHours(safeMillis)
            val mins = TimeUnit.MILLISECONDS.toMinutes(safeMillis) % 60
            val secs = TimeUnit.MILLISECONDS.toSeconds(safeMillis) % 60
            return if (totalHours > 0) {
                "%02d:%02d:%02d".format(Locale.US, totalHours, mins, secs)
            } else {
                "%02d:%02d".format(Locale.US, mins, secs)
            }
        }
    }

    // ── Location broadcast receiver ───────────────────────────────────────────
    private val locationReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != LocationService.ACTION_LOCATION_UPDATE) return
            val lat = intent.getDoubleExtra(LocationService.EXTRA_LAT, 0.0)
            val lng = intent.getDoubleExtra(LocationService.EXTRA_LNG, 0.0)
            updateUserMapPosition(lat, lng)
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Make this draw over everything, prevent screenshots, keep screen on
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_SECURE
        )
        setContentView(R.layout.activity_lock_overlay)

        // Extract intent extras
        blockedPackage = intent.getStringExtra(EXTRA_BLOCKED_PACKAGE) ?: ""
        scheduleId = intent.getIntExtra(EXTRA_SCHEDULE_ID, -1)
        gymLat = intent.getDoubleExtra(EXTRA_GYM_LAT, 0.0)
        gymLng = intent.getDoubleExtra(EXTRA_GYM_LNG, 0.0)
        deadlineTimeStr = intent.getStringExtra(EXTRA_DEADLINE) ?: ""

        bindViews()
        setupMap()
        startDeadlineCountdown()
        setupHoldButton()

        // Register for GPS updates to animate the live map
        LocalBroadcastManager.getInstance(this).registerReceiver(
            locationReceiver,
            IntentFilter(LocationService.ACTION_LOCATION_UPDATE)
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        deadlineCountDown?.cancel()
        holdUpdateHandler.removeCallbacksAndMessages(null)
        LocalBroadcastManager.getInstance(this).unregisterReceiver(locationReceiver)
        scope.cancel()
    }

    // ── Prevent back/recent to dismiss the overlay ────────────────────────────
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Intentionally do nothing — overlay is un-dismissable
    }

    // ── UI setup ──────────────────────────────────────────────────────────────

    private fun bindViews() {
        tvBlockedApp = findViewById(R.id.tvBlockedApp)
        tvCountdown = findViewById(R.id.tvCountdown)
        tvHoldProgress = findViewById(R.id.tvHoldProgress)
        holdButton = findViewById(R.id.holdButton)
        tvHoldInstruction = findViewById(R.id.tvHoldInstruction)

        val appLabel = try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(blockedPackage, 0)
            ).toString()
        } catch (e: Exception) { blockedPackage }

        tvBlockedApp.text = "$appLabel is blocked"
    }

    private fun setupMap() {
        val mapFragment = supportFragmentManager
            .findFragmentById(R.id.lockMapFragment) as? SupportMapFragment
        mapFragment?.getMapAsync(this)
    }

    override fun onMapReady(map: GoogleMap) {
        googleMap = map

        // Apply dark map style
        try {
            map.setMapStyle(
                MapStyleOptions.loadRawResourceStyle(this, R.raw.map_style_dark)
            )
        } catch (e: Exception) {
            Log.w(tag, "Dark map style not found, using default")
        }

        map.uiSettings.apply {
            isZoomControlsEnabled = false
            isMyLocationButtonEnabled = false
            isScrollGesturesEnabled = false
            isZoomGesturesEnabled = false
        }

        val gymLatLng = LatLng(gymLat, gymLng)

        // Draw 100m geofence circle
        map.addCircle(
            CircleOptions()
                .center(gymLatLng)
                .radius(100.0)
                .strokeColor(0xFF00E5FF.toInt())
                .strokeWidth(3f)
                .fillColor(0x2200E5FF.toInt())
        )

        // Gym marker
        gymMarker = map.addMarker(
            MarkerOptions()
                .position(gymLatLng)
                .title("Your Gym")
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_CYAN))
        )

        map.moveCamera(CameraUpdateFactory.newLatLngZoom(gymLatLng, 15f))
    }

    private fun updateUserMapPosition(lat: Double, lng: Double) {
        val userLatLng = LatLng(lat, lng)
        runOnUiThread {
            googleMap?.let { map ->
                userMarker?.remove()
                userMarker = map.addMarker(
                    MarkerOptions()
                        .position(userLatLng)
                        .title("You")
                        .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
                )
                // Animate camera to keep both markers visible
                val builder = com.google.android.gms.maps.model.LatLngBounds.Builder()
                    .include(userLatLng)
                    .include(LatLng(gymLat, gymLng))
                try {
                    map.animateCamera(
                        CameraUpdateFactory.newLatLngBounds(builder.build(), 80)
                    )
                } catch (e: Exception) { /* bounds may be invalid if too close */ }
            }
        }
    }

    // ── Deadline countdown ────────────────────────────────────────────────────

    private fun startDeadlineCountdown() {
        if (deadlineTimeStr.isBlank()) return
        val parts = deadlineTimeStr.split(":")
        if (parts.size < 2) return

        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, parts[0].toIntOrNull() ?: 0)
        cal.set(Calendar.MINUTE, parts[1].toIntOrNull() ?: 0)
        cal.set(Calendar.SECOND, 0)

        val nowMs = System.currentTimeMillis()
        val deadlineMs = cal.timeInMillis
        val remainingMs = (deadlineMs - nowMs).coerceAtLeast(0L)

        deadlineCountDown = object : CountDownTimer(remainingMs, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                tvCountdown.text = formatRemainingTime(millisUntilFinished)
            }

            override fun onFinish() {
                tvCountdown.text = "00:00"
                // Window expired — overlay will be removed by LockdownService stopping itself
            }
        }.start()
    }

    // ── 60-second hold button ─────────────────────────────────────────────────

    private fun setupHoldButton() {
        holdButton.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    holdStartTime = System.currentTimeMillis()
                    tvHoldInstruction.text = "Keep holding — releasing resets!"
                    startHoldProgressUpdates()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Any release BEFORE 60s resets the timer completely
                    holdStartTime = 0L
                    holdUpdateHandler.removeCallbacksAndMessages(null)
                    tvHoldProgress.text = "HOLD"
                    tvHoldInstruction.text = "Hold for 60 seconds to unlock"
                    resetHoldButtonVisual()
                    true
                }
                else -> false
            }
        }
    }

    private fun startHoldProgressUpdates() {
        val tickRunnable = object : Runnable {
            override fun run() {
                if (holdStartTime == 0L) return   // was reset

                val elapsed = System.currentTimeMillis() - holdStartTime
                val pct = (elapsed.toFloat() / holdRequiredMs).coerceIn(0f, 1f)
                val secsHeld = (elapsed / 1000).coerceAtMost(60)

                tvHoldProgress.text = "${60 - secsHeld}s"
                updateHoldButtonVisual(pct)

                if (elapsed >= holdRequiredMs) {
                    // 🎉 60 seconds hold complete — unlock!
                    onHoldComplete()
                } else {
                    holdUpdateHandler.postDelayed(this, 100L)
                }
            }
        }
        holdUpdateHandler.post(tickRunnable)
    }

    private fun updateHoldButtonVisual(progress: Float) {
        holdButton.progress = progress
        holdButton.alpha = 0.7f + (0.3f * progress)
    }

    private fun resetHoldButtonVisual() {
        holdButton.progress = 0f
        holdButton.alpha = 1.0f
    }

    private fun onHoldComplete() {
        Log.i(tag, "60-second hold complete. Dismissing lock overlay.")

        // Haptic feedback
        vibrate()

        // Report bypass to backend
        scope.launch {
            try {
                RetrofitClient.create(this@LockOverlayActivity)
                    .bypassUsed(BypassRequest(scheduleId = scheduleId))
            } catch (e: Exception) {
                Log.e(tag, "Bypass POST failed: ${e.message}")
            }
        }

        // Dismiss the overlay
        finish()
    }

    private fun vibrate() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            val vm = getSystemService(VibratorManager::class.java)
            vm.defaultVibrator.vibrate(
                VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        } else {
            @Suppress("DEPRECATION")
            val v = getSystemService(Vibrator::class.java)
            v.vibrate(VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }
}
