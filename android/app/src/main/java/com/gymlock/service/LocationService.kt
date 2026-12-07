package com.gymlock.service

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.android.gms.location.*
import com.gymlock.GymLockApp
import com.gymlock.R
import com.gymlock.utils.MockLocationDetector

/**
 * LocationService — Foreground service that provides continuous GPS updates.
 *
 * Uses FusedLocationProviderClient with a 5-second update interval.
 * On every fix:
 *  1. Checks [MockLocationDetector.isMock] for fake GPS.
 *  2. Broadcasts the result (lat, lng, isMock) via LocalBroadcast.
 *  3. LockdownService receives and processes geofence + mock logic.
 */
class LocationService : Service() {

    private val tag = "LocationService"
    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback

    private var gymLat: Double = 0.0
    private var gymLng: Double = 0.0
    private var scheduleId: Int = -1

    companion object {
        const val EXTRA_GYM_LAT = "extra_gym_lat"
        const val EXTRA_GYM_LNG = "extra_gym_lng"
        const val EXTRA_SCHEDULE_ID = "extra_schedule_id"

        // LocalBroadcast action + extras
        const val ACTION_LOCATION_UPDATE = "com.gymlock.LOCATION_UPDATE"
        const val EXTRA_LAT = "lat"
        const val EXTRA_LNG = "lng"
        const val EXTRA_IS_MOCK = "is_mock"

        private const val NOTIFICATION_ID = 1002
    }

    override fun onCreate() {
        super.onCreate()
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        startForeground(NOTIFICATION_ID, buildNotification())
        setupLocationCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        gymLat = intent?.getDoubleExtra(EXTRA_GYM_LAT, 0.0) ?: 0.0
        gymLng = intent?.getDoubleExtra(EXTRA_GYM_LNG, 0.0) ?: 0.0
        scheduleId = intent?.getIntExtra(EXTRA_SCHEDULE_ID, -1) ?: -1

        startLocationUpdates()
        Log.d(tag, "LocationService started. Target: ($gymLat, $gymLng)")
        return START_STICKY
    }

    private fun setupLocationCallback() {
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val location = result.lastLocation ?: return
                val isMock = MockLocationDetector.isMock(location)

                Log.d(tag, "GPS fix: (${location.latitude}, ${location.longitude}), mock=$isMock")

                // Broadcast to LockdownService
                val intent = Intent(ACTION_LOCATION_UPDATE).apply {
                    putExtra(EXTRA_LAT, location.latitude)
                    putExtra(EXTRA_LNG, location.longitude)
                    putExtra(EXTRA_IS_MOCK, isMock)
                }
                LocalBroadcastManager.getInstance(this@LocationService).sendBroadcast(intent)
            }
        }
    }

    private fun startLocationUpdates() {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000L)
            .setMinUpdateIntervalMillis(2_000L)
            .setMinUpdateDistanceMeters(5f)          // only update if moved >5m
            .setWaitForAccurateLocation(false)
            .build()

        try {
            fusedClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Log.e(tag, "Location permission not granted: ${e.message}")
            stopSelf()
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, GymLockApp.CHANNEL_SERVICE)
            .setContentTitle("GymLock GPS")
            .setContentText("Tracking location to gym…")
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        fusedClient.removeLocationUpdates(locationCallback)
        Log.d(tag, "LocationService destroyed")
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
