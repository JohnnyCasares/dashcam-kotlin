package dev.dashcam.poc.data

import android.os.SystemClock

/**
 * The time of a trip, for its videos and its log. The phone's clock can be wrong, and be put right while the trip
 * lasts, so it is read only once, for the name of the first video. From there on, how long the phone has been
 * running tells the time.
 */
class TripClock(
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val sinceStartMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Trip(val id: Long, val startOfPhoneMs: Long)

    /** Written and read on different threads. */
    @Volatile
    private var trip: Trip? = null

    fun now(): Long = nowMs()

    /** The trip begins now. Its id is the time that its first video is named after. */
    fun start(tripId: Long) {
        trip = Trip(tripId, tripId - sinceStartMs())
    }

    /** Now, in the time of this trip. Null unless it is the latest one. */
    fun nowIn(tripId: Long): Long? = startOfPhoneMs(tripId)?.plus(sinceStartMs())

    /** When the phone was started, in the time of this trip. Null unless it is the latest one. */
    fun startOfPhoneMs(tripId: Long): Long? = trip?.takeIf { it.id == tripId }?.startOfPhoneMs
}
