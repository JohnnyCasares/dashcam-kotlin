package dev.dashcam.poc.data

/**
 * Tells the time from how long the phone has been running, so that it never jumps within a trip. The
 * phone's clock is read once a trip: it can be wrong, and be put right while the trip lasts.
 */
internal class TripClock(private val nowMs: () -> Long, private val sinceStartMs: () -> Long) {
    private var tripId: Long? = null
    private var startOfPhoneMs = 0L

    /** When the phone had been running for [sinceStartMs]. */
    fun timeOf(sinceStartMs: Long, tripId: Long): Long {
        if (this.tripId != tripId) {
            this.tripId = tripId
            startOfPhoneMs = nowMs() - this.sinceStartMs()
        }
        return startOfPhoneMs + sinceStartMs
    }
}
