package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration

/** Where the phone is. */
interface LocationSource {
    /** The switch for the whole phone. */
    fun isTurnedOn(): Boolean

    /**
     * Positions, about one a second, for as long as this is collected. Fails without the permission. The
     * times within one trip go on evenly, also when the phone's clock is changed.
     */
    fun updates(tripId: Long, isPrecise: Boolean): Flow<LocationUpdate>
}

sealed interface LocationUpdate {
    /** [age]: how long ago the phone was there. */
    data class Position(val point: TrackPoint, val age: Duration) : LocationUpdate

    /** The user has turned the location of the whole phone on or off. */
    data class Switched(val isOn: Boolean) : LocationUpdate

    /** The last update: this phone cannot say where it is. */
    data object Unavailable : LocationUpdate
}

/** At most one log per trip, stored on this phone only. */
interface TripLogStore {
    /** The trips that have a log; null until [load] has succeeded. */
    val trips: StateFlow<Set<Long>?>

    /** Throws if storage is unavailable. */
    suspend fun load()

    /**
     * Adds to the end of the log, or begins it. [isContinued]: the first segment goes on where the last
     * one in the log ended. Throws if that is impossible; then nothing was added.
     */
    suspend fun append(tripId: Long, track: TripTrack, isContinued: Boolean)

    /** Null if there is none. Throws if it cannot be read. */
    suspend fun read(tripId: Long): TripTrack?

    /** False if it is still there. */
    suspend fun delete(tripId: Long): Boolean
}

/** The logs of trips that have ended, to read only. */
interface FinishedTripLogs {
    /** Null while unknown. */
    val trips: StateFlow<Set<Long>?>

    /** Null if there is none, or if the trip is still being recorded. Throws if it cannot be read. */
    suspend fun read(tripId: Long): TripTrack?
}

/** Hands a copy of a log to another app that the user chooses. */
interface TripLogSharing {
    /** Throws if the copy cannot be made or no app can be asked. */
    suspend fun share(track: TripTrack)

    /** Deletes the copies. */
    suspend fun clear()
}

/** What the log of the running trip is doing. */
enum class TripLogState {
    /** Nothing is being recorded, or the user does not want a log. */
    Off,
    Logging,
    Searching,

    /** Only an area is logged, because the user has not allowed more. */
    Approximate,

    /** The location of the whole phone is turned off. */
    TurnedOff,
    NotAllowed,

    /** This phone cannot do it, or the log has failed. */
    Unavailable,
}
