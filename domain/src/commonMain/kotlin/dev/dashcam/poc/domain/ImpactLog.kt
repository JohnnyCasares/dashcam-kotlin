package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.StateFlow

/** One line in the log of the impact test. */
enum class ImpactLogEvent(val key: String) {
    Start("start"),

    /** The rule reacted. */
    Reaction("reaction"),

    /** At least half of the change of speed, but no reaction. */
    Nearly("nearly"),

    /** How long it has listened, written once in a while. */
    Listened("listened"),

    /** The sensor could not be used. */
    Failed("failed"),
    End("end"),
}

/** Of a whole trip up to now. */
data class ImpactCounts(
    val listenedMs: Long = 0,
    val values: Long = 0,
    /** Between two values. */
    val longestGapMs: Long = 0,
    val reactions: Int = 0,
    /** Also those that have no line of their own. */
    val nearly: Int = 0,
)

data class ImpactLogRow(
    /** In the time of the trip. */
    val timeMs: Long,
    val event: ImpactLogEvent,
    val counts: ImpactCounts,
    /** Only for [ImpactLogEvent.Reaction] and [ImpactLogEvent.Nearly]. */
    val figures: ImpactFigures? = null,
)

/** At most one log per trip, stored on this phone only. */
interface ImpactLogStore : LogStore {
    /**
     * Adds whole lines to the end of the log, which are safe then even if the phone loses its power next. [head] only
     * begins a new one. Throws if that is impossible.
     */
    suspend fun append(tripId: Long, head: String, lines: String)

    /** Its whole lines. Null if there is none. Throws if it cannot be read. */
    suspend fun read(tripId: Long): String?

    /** Of all logs together. */
    suspend fun sizeBytes(): Long
}

/** Hands a copy of a log to another app that the user chooses. */
interface ImpactLogSharing {
    /** Throws if the copy cannot be made or no app can be asked. */
    suspend fun share(tripId: Long, log: String)

    /** Deletes the copies. */
    suspend fun clear()
}

/** Over all trips, also those whose logs are gone. */
data class ImpactTotals(val listenedMs: Long = 0, val reactions: Int = 0)

interface ImpactTotalsStore {
    val totals: StateFlow<ImpactTotals>

    /** Can be called on any thread. */
    fun add(listenedMs: Long, reactions: Int)

    fun clear()
}
