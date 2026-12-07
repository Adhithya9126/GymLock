package com.gymlock.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.gymlock.GymLockApp
import com.gymlock.R
import com.gymlock.data.api.GymLockApiService
import com.gymlock.data.api.RetrofitClient
import com.gymlock.data.models.CheckInRequest
import com.gymlock.ui.lock.LockOverlayActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * LockdownService — Core foreground service that enforces the app block.
 *
 * Lifecycle:
 *  - Started at "Lockdown Time" (or restarted on boot via BootReceiver).
 *  - Polls every 1 second using UsageStatsManager to detect the foreground app.
 *  - If foreground app ∈ blacklist → launches LockOverlayActivity.
 *  - Receives LocalBroadcast from LocationService with GPS updates.
 *  - On geofence entry (and no mock GPS) → calls /api/checkin and stops lockdown.
 *  - On mock GPS detected → calls /api/checkin with is_mock=true.
 */
class LockdownService : Service() {

    private val tag = "LockdownService"
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var usageStatsManager: UsageStatsManager
    private lateinit var api: GymLockApiService

    private var blockedPackages: Set<String> = emptySet()
    private var scheduleId: Int = -1
    private var gymLat: Double = 0.0
    private var gymLng: Double = 0.0
    private var deadlineTimeStr: String = ""

    private var checkedIn = false
    private var lockShowing = false
    private var pollingStarted = false

    companion object {
        const val ACTION_STOP = "com.gymlock.STOP_LOCKDOWN"
        const val EXTRA_PACKAGES = "extra_packages"
        const val EXTRA_SCHEDULE_ID = "extra_schedule_id"
        const val EXTRA_GYM_LAT = "extra_gym_lat"
        const val EXTRA_GYM_LNG = "extra_gym_lng"
        const val EXTRA_DEADLINE = "extra_deadline"
        private const val PREFS_NAME = "gymlock_lockdown_prefs"
        private const val KEY_ACTIVE = "is_active"
        private const val KEY_SCHEDULE_ID = "schedule_id"
        private const val KEY_GYM_LAT = "gym_lat"
        private const val KEY_GYM_LNG = "gym_lng"
        private const val KEY_DEADLINE = "deadline"
        private const val KEY_PACKAGES = "packages"
        private const val NOTIFICATION_ID = 1001
        private const val POLL_INTERVAL_MS = 1000L

        fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val r = 6_371_000.0
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dPhi = Math.toRadians(lat2 - lat1)
            val dLambda = Math.toRadians(lng2 - lng1)
            val sinHalfPhi = Math.sin(dPhi / 2)
            val sinHalfLambda = Math.sin(dLambda / 2)
            val a = sinHalfPhi * sinHalfPhi +
                Math.cos(phi1) * Math.cos(phi2) * sinHalfLambda * sinHalfLambda
            return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        }
    }

    private val locationReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != LocationService.ACTION_LOCATION_UPDATE) return
            val lat = intent.getDoubleExtra(LocationService.EXTRA_LAT, 0.0)
            val lng = intent.getDoubleExtra(LocationService.EXTRA_LNG, 0.0)
            val isMock = intent.getBooleanExtra(LocationService.EXTRA_IS_MOCK, false)
            onLocationUpdate(lat, lng, isMock)
        }
    }

    // ── Polling runnable ──────────────────────────────────────────────────────
    private val pollRunnable = object : Runnable {
        override fun run() {
            checkForegroundApp()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        api = RetrofitClient.create(this)
        startForeground(NOTIFICATION_ID, buildServiceNotification())
        LocalBroadcastManager.getInstance(this).registerReceiver(
            locationReceiver,
            IntentFilter(LocationService.ACTION_LOCATION_UPDATE)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            clearPersistedState()
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent != null && intent.hasExtra(EXTRA_SCHEDULE_ID)) {
            scheduleId = intent.getIntExtra(EXTRA_SCHEDULE_ID, -1)
            gymLat = intent.getDoubleExtra(EXTRA_GYM_LAT, 0.0)
            gymLng = intent.getDoubleExtra(EXTRA_GYM_LNG, 0.0)
            deadlineTimeStr = intent.getStringExtra(EXTRA_DEADLINE) ?: ""
            val packages = intent.getStringArrayListExtra(EXTRA_PACKAGES) ?: arrayListOf()
            blockedPackages = packages.toSet()
            persistState()
        } else {
            // Restored by BootReceiver or START_STICKY
            if (!restorePersistedState()) {
                Log.i(tag, "No active lockdown state to restore; stopping service.")
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (scheduleId < 0) {
            Log.w(tag, "Invalid scheduleId ($scheduleId); stopping service.")
            stopSelf()
            return START_NOT_STICKY
        }

        // Start GPS tracking service
        val locIntent = Intent(this, LocationService::class.java).apply {
            putExtra(LocationService.EXTRA_GYM_LAT, gymLat)
            putExtra(LocationService.EXTRA_GYM_LNG, gymLng)
            putExtra(LocationService.EXTRA_SCHEDULE_ID, scheduleId)
        }
        startForegroundService(locIntent)

        if (!pollingStarted) {
            pollingStarted = true
            handler.post(pollRunnable)
        }
        Log.d(tag, "LockdownService started. Schedule=$scheduleId, Blocking=$blockedPackages")
        return START_STICKY
    }

    private fun persistState() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ACTIVE, true)
            .putInt(KEY_SCHEDULE_ID, scheduleId)
            .putString(KEY_GYM_LAT, gymLat.toString())
            .putString(KEY_GYM_LNG, gymLng.toString())
            .putString(KEY_DEADLINE, deadlineTimeStr)
            .putStringSet(KEY_PACKAGES, blockedPackages)
            .apply()
    }

    private fun restorePersistedState(): Boolean {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return false
        scheduleId = prefs.getInt(KEY_SCHEDULE_ID, -1)
        gymLat = prefs.getString(KEY_GYM_LAT, null)?.toDoubleOrNull() ?: 0.0
        gymLng = prefs.getString(KEY_GYM_LNG, null)?.toDoubleOrNull() ?: 0.0
        deadlineTimeStr = prefs.getString(KEY_DEADLINE, "") ?: ""
        blockedPackages = prefs.getStringSet(KEY_PACKAGES, emptySet())?.toSet() ?: emptySet()
        return scheduleId >= 0
    }

    private fun clearPersistedState() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }

    // ── Foreground app detection ──────────────────────────────────────────────
    private fun checkForegroundApp() {
        if (blockedPackages.isEmpty()) return

        val now = System.currentTimeMillis()
        var foregroundPkg: String? = null

        val events = usageStatsManager.queryEvents(now - 10_000, now)
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                foregroundPkg = event.packageName
            }
        }

        if (foregroundPkg == null) {
            val stats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - 10_000,
                now
            )
            foregroundPkg = stats?.maxByOrNull { it.lastTimeUsed }?.packageName
        }

        if (foregroundPkg == null) return

        // Skip our own package to avoid recursive lock
        if (foregroundPkg == packageName) {
            lockShowing = false
            return
        }

        if (foregroundPkg in blockedPackages && !lockShowing) {
            Log.d(tag, "Blocked app detected in foreground: $foregroundPkg")
            lockShowing = true
            launchLockOverlay(foregroundPkg)
        } else if (foregroundPkg !in blockedPackages) {
            lockShowing = false
        }
    }

    fun launchLockOverlay(blockedPackage: String) {
        val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(LockOverlayActivity.EXTRA_BLOCKED_PACKAGE, blockedPackage)
            putExtra(LockOverlayActivity.EXTRA_SCHEDULE_ID, scheduleId)
            putExtra(LockOverlayActivity.EXTRA_GYM_LAT, gymLat)
            putExtra(LockOverlayActivity.EXTRA_GYM_LNG, gymLng)
            putExtra(LockOverlayActivity.EXTRA_DEADLINE, deadlineTimeStr)
        }
        startActivity(lockIntent)
    }

    /**
     * Processes GPS fixes from LocationService.
     */
    fun onLocationUpdate(lat: Double, lng: Double, isMock: Boolean) {
        if (checkedIn) return

        serviceScope.launch {
            if (isMock) {
                // Anti-cheat: immediately report mock GPS as failure
                Log.w(tag, "MOCK GPS DETECTED at ($lat, $lng) — reporting failure")
                reportCheckin(lat, lng, isMock = true)
                checkedIn = true
                return@launch
            }

            // Calculate distance to gym
            val dist = haversineMeters(lat, lng, gymLat, gymLng)
            Log.d(tag, "Distance to gym: %.1fm".format(dist))

            if (dist <= 100.0) {
                Log.i(tag, "Geofence entered. Reporting valid check-in.")
                reportCheckin(lat, lng, isMock = false)
                checkedIn = true
                clearPersistedState()
                handler.post { stopSelf() }
            }
        }
    }

    private suspend fun reportCheckin(lat: Double, lng: Double, isMock: Boolean) {
        try {
            api.checkIn(CheckInRequest(lat = lat, lng = lng, isMock = isMock, scheduleId = scheduleId))
        } catch (e: Exception) {
            Log.e(tag, "Check-in API call failed: ${e.message}")
            // Default-deny: failure is assumed server-side anyway
        }
    }

    // ── Notification ──────────────────────────────────────────────────────────
    private fun buildServiceNotification(): Notification {
        val stopIntent = Intent(this, LockdownService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
        )

        return NotificationCompat.Builder(this, GymLockApp.CHANNEL_SERVICE)
            .setContentTitle("GymLock Active")
            .setContentText("Tracking your gym session…")
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        pollingStarted = false
        handler.removeCallbacks(pollRunnable)
        LocalBroadcastManager.getInstance(this).unregisterReceiver(locationReceiver)
        serviceScope.cancel()
        stopService(Intent(this, LocationService::class.java))
        Log.d(tag, "LockdownService destroyed")
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
