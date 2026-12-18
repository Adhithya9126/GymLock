package com.gymlock.ui.main

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleTimeValidationTest {

    @Test
    fun acceptsValid24HourTimes() {
        assertTrue(DashboardFragment.isValidTimeHHMM("00:00"))
        assertTrue(DashboardFragment.isValidTimeHHMM("05:45"))
        assertTrue(DashboardFragment.isValidTimeHHMM("23:59"))
        assertTrue(DashboardFragment.isValidTimeHHMM(" 06:30 "))
    }

    @Test
    fun rejectsMalformedOrOutOfRangeTimes() {
        assertFalse(DashboardFragment.isValidTimeHHMM(""))
        assertFalse(DashboardFragment.isValidTimeHHMM("5:45"))
        assertFalse(DashboardFragment.isValidTimeHHMM("24:00"))
        assertFalse(DashboardFragment.isValidTimeHHMM("12:60"))
        assertFalse(DashboardFragment.isValidTimeHHMM("ab:cd"))
    }
}
