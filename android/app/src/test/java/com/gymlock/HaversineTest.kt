package com.gymlock.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HaversineTest {

    @Test
    fun sameCoordinatesReturnZeroDistance() {
        val dist = LockdownService.haversineMeters(12.9716, 77.5946, 12.9716, 77.5946)
        assertEquals(0.0, dist, 0.001)
    }

    @Test
    fun nearbyPointIsWithinGeofence() {
        // ~55m north of gym coordinate
        val dist = LockdownService.haversineMeters(12.9716, 77.5946, 12.9721, 77.5946)
        assertTrue("Expected < 100m, got $dist", dist < 100.0)
    }

    @Test
    fun distantPointIsOutsideGeofence() {
        // ~1.1km away
        val dist = LockdownService.haversineMeters(12.9716, 77.5946, 12.9816, 77.5946)
        assertTrue("Expected > 1000m, got $dist", dist > 1000.0)
    }
}
