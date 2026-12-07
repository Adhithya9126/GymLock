package com.gymlock.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.gymlock.GymLockApp
import com.gymlock.R
import com.gymlock.data.api.RetrofitClient
import com.gymlock.data.api.TOKEN_KEY
import com.gymlock.data.api.dataStore
import com.gymlock.ui.main.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * GymLockFCMService — Handles incoming Firebase Cloud Messaging push notifications.
 *
 * Events handled:
 *  - "penalty_applied"   → High-priority red alert notification with deduction details
 *  - "lockdown_active"   → Medium-priority lockdown notification
 *  - "mock_gps_detected" → Immediate failure notification
 *
 * Also handles FCM token refresh and syncs new token to backend.
 */
class GymLockFCMService : FirebaseMessagingService() {

    private val tag = "GymLockFCM"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.i(tag, "FCM token refreshed. Syncing to backend.")
        scope.launch {
            try {
                val jwt = applicationContext.dataStore.data.first()[TOKEN_KEY]
                if (jwt.isNullOrBlank()) return@launch
                RetrofitClient.create(this@GymLockFCMService)
                    .updateFcmToken(mapOf("fcm_token" to token))
            } catch (e: Exception) {
                Log.e(tag, "Failed to sync FCM token: ${e.message}")
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        Log.d(tag, "FCM received: ${message.data}")

        val event = message.data["event"]
        val title = message.notification?.title ?: when (event) {
            "penalty_applied"   -> "💸 Penalty Applied"
            "lockdown_active"   -> "🔒 Lockdown Active"
            "mock_gps_detected" -> "🚨 Fake GPS Detected"
            else                -> "GymLock"
        }
        val body = message.notification?.body ?: message.data["body"] ?: ""

        showNotification(title = title, body = body, event = event)
    }

    private fun showNotification(title: String, body: String, event: String?) {
        val nm = getSystemService(NotificationManager::class.java)

        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val tapPi = PendingIntent.getActivity(
            this, 0, tapIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, GymLockApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(tapPi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .apply {
                if (event == "penalty_applied" || event == "mock_gps_detected") {
                    color = 0xFFFF1744.toInt()   // red accent for failure events
                }
            }
            .build()

        nm.notify(System.currentTimeMillis().toInt(), notif)
    }
}
