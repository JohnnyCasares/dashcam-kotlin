package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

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
