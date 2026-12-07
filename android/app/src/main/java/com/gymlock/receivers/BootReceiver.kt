package com.gymlock.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.datastore.preferences.core.stringPreferencesKey
import com.gymlock.data.api.TOKEN_KEY
import com.gymlock.data.api.dataStore
import com.gymlock.service.LockdownService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * BootReceiver — Restarts GymLock foreground services after device reboot.
 *
 * Triggered by:
 *  - android.intent.action.BOOT_COMPLETED
 *  - android.intent.action.QUICKBOOT_POWERON (HTC/OnePlus)
 *  - com.htc.intent.action.QUICKBOOT_POWERON (HTC)
 *
 * Only restarts if a JWT token exists (user is logged in) and the current
 * time is within an active schedule window. Simplified: always restart
 * the service; it checks schedule state internally.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) return

        Log.i("BootReceiver", "Device booted. Checking if lockdown should restart.")

        // Only restart if user is logged in
        val token = runBlocking {
            context.dataStore.data.first()[TOKEN_KEY]
        }

        if (token.isNullOrBlank()) {
            Log.d("BootReceiver", "No JWT token found. Not starting service.")
            return
        }

        // The LockdownService will check schedules and stop itself if not in window
        val serviceIntent = Intent(context, LockdownService::class.java)
        context.startForegroundService(serviceIntent)
        Log.i("BootReceiver", "LockdownService restarted after boot.")
    }
}
