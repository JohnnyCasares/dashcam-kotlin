package dev.dashcam.poc.data

import kotlin.test.Test
import kotlin.test.assertEquals

class AccelerationClockTest {
    private val hour = 3_600_000_000_000

    @Test
    fun aSensorThatCountsFromAnotherMomentIsPutRight() {
        assertEquals(0, clockCorrection(firstNs = hour - 500_000_000, nowNs = hour), "Late by a packet")
        assertEquals(hour, clockCorrection(firstNs = hour, nowNs = 2 * hour), "Did not count while the phone slept")
        assertEquals(-hour, clockCorrection(firstNs = 2 * hour, nowNs = hour))
    }
}
