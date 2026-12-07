package com.gymlock.utils

import android.location.Location
import android.os.Build

/**
 * Anti-cheat: Detect mock/fake GPS locations.
 *
 * - Android 12+ (API 31): uses [Location.isMock] (non-deprecated)
 * - Android 8-11:         uses deprecated [Location.isFromMockProvider]
 *
 * If a mock is detected, the app immediately sends is_mock=true to the backend,
 * which the judgment engine treats as a failure regardless of physical position.
 */
object MockLocationDetector {

    @Suppress("DEPRECATION")
    fun isMock(location: Location): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            location.isMock
        } else {
            location.isFromMockProvider
        }
    }
}
