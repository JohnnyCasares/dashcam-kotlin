package dev.dashcam.poc.data

import kotlin.test.Test
import kotlin.test.assertEquals

class TripClockTest {
    private var now = 1_000_000L
    private var sinceStart = 5_000L
    private val clock = TripClock({ now }, { sinceStart })

    @Test
    fun aTripKeepsItsTimeWhenThePhonesClockIsChanged() {
        assertEquals(1_000_000, clock.timeOf(sinceStartMs = 5_000, tripId = 1))
        sinceStart += 10_000
        now -= 3_600_000
        assertEquals(1_010_000, clock.timeOf(sinceStartMs = 15_000, tripId = 1))
    }

    @Test
    fun theNextTripUsesTheChangedClock() {
        clock.timeOf(sinceStartMs = 5_000, tripId = 1)
        sinceStart += 10_000
        now -= 3_600_000
        assertEquals(now, clock.timeOf(sinceStartMs = 15_000, tripId = 2))
    }
}
