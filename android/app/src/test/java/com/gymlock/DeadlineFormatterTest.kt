package com.gymlock.ui.lock

import org.junit.Assert.assertEquals
import org.junit.Test

class DeadlineFormatterTest {

    @Test
    fun formatsMinutesAndSecondsWhenUnderOneHour() {
        assertEquals("00:00", LockOverlayActivity.formatRemainingTime(0L))
        assertEquals("05:09", LockOverlayActivity.formatRemainingTime(309_000L))
        assertEquals("59:59", LockOverlayActivity.formatRemainingTime(3_599_000L))
    }

    @Test
    fun formatsHoursMinutesSecondsWhenAtLeastOneHour() {
        assertEquals("01:00:00", LockOverlayActivity.formatRemainingTime(3_600_000L))
        assertEquals("02:15:05", LockOverlayActivity.formatRemainingTime(8_105_000L))
    }

    @Test
    fun clampsNegativeDurationToZero() {
        assertEquals("00:00", LockOverlayActivity.formatRemainingTime(-5_000L))
    }
}
