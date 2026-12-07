package com.gymlock

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class GymLockApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)

            // Foreground service channel (persistent "Gym Tracker Active" notification)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SERVICE,
                    "GymLock Active",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shown while gym tracking is running"
                    setShowBadge(false)
                }
            )

            // Alert channel (penalty / lockdown events — high priority)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ALERTS,
                    "GymLock Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Penalty and lockdown notifications"
                    enableLights(true)
                    lightColor = 0xFFFF1744.toInt()
                }
            )
        }
    }

    companion object {
        const val CHANNEL_SERVICE = "gymlock_service"
        const val CHANNEL_ALERTS = "gymlock_alerts"
    }
}
