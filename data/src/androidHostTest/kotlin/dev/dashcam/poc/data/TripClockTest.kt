package dev.dashcam.poc.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TripClockTest {
    private var now = 1_000_000L
    private var sinceStart = 5_000L
    private val clock = TripClock({ now }, { sinceStart })

    @Test
    fun theTimeCountsFromTheNameOfTheFirstVideoWhateverHappensToThePhonesClock() {
        clock.start(tripId = 1_000_000)
        sinceStart += 10_000
        // Put right before the first position is there.
        now -= 3_600_000
        assertEquals(995_000, clock.startOfPhoneMs(tripId = 1_000_000))
        assertEquals(1_010_000, clock.startOfPhoneMs(tripId = 1_000_000)!! + sinceStart)
    }

    @Test
    fun onlyTheLatestTripIsKnown() {
        assertNull(clock.startOfPhoneMs(tripId = 1))
        clock.start(tripId = 1)
        sinceStart += 10_000
        clock.start(tripId = 2_000_000)
        assertEquals(1_985_000, clock.startOfPhoneMs(tripId = 2_000_000))
        assertNull(clock.startOfPhoneMs(tripId = 1))
    }
}
