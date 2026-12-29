package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Logs that belong to trips. */
interface LogStore {
    /** The trips that have a log; null until [load] has succeeded. */
    val trips: StateFlow<Set<Long>?>

    /** Throws if storage is unavailable. */
    suspend fun load()

    /** False if it is still there. */
    suspend fun delete(tripId: Long): Boolean
}

/**
 * Deletes each log with the last video of its trip: as long as one is left, or is still being saved, the whole log
 * stays. Runs until cancelled.
 */
internal suspend fun LogStore.followVideos(
    repository: RecordingRepository,
    session: StateFlow<SessionState>,
    onProblem: (Throwable) -> Unit,
    delete: suspend (tripId: Long) -> Unit,
) {
    combine(
        repository.recordings.filterNotNull(),
        trips.filterNotNull(),
        session.map { it.currentTripId }.distinctUntilChanged(),
    ) { _, logged, _ -> logged }.collect { logged ->
        if (logged.isEmpty()) return@collect
        attempt(onProblem) {
            // Asks the storage, because the list does not show videos that could not be saved yet.
            val withVideos = repository.tripIds()
            for (tripId in logged - withVideos) {
                if (tripId != session.value.currentTripId) delete(tripId)
            }
        }
    }
}

/** The logs of one kind, of trips that have ended, to read only. */
interface FinishedLogs<out T : Any> {
    /** Null while unknown. */
    val trips: StateFlow<Set<Long>?>

    /** Null if there is none, or if the trip is still being recorded. Throws if it cannot be read. */
    suspend fun read(tripId: Long): T?
}

internal fun <T : Any> LogStore.finished(
    session: StateFlow<SessionState>,
    scope: CoroutineScope,
    read: suspend (tripId: Long) -> T?,
): FinishedLogs<T> = object : FinishedLogs<T> {
    override val trips = combine(this@finished.trips, session) { logged, state -> logged?.minus(setOfNotNull(state.currentTripId)) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    override suspend fun read(tripId: Long): T? = if (tripId == session.value.currentTripId) null else read.invoke(tripId)
}

/** Whatever is thrown would otherwise end the app, and a recording with it. */
internal suspend fun attempt(onProblem: (Throwable) -> Unit, action: suspend () -> Unit) {
    try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        onProblem(e)
    }
}
