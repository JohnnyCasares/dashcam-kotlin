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
import kotlinx.coroutines.launch

/**
 * The stored logs. A log goes with the last video of its trip: as long as one is left, or is still being
 * saved, the whole log stays.
 */
class TripLogs(
    private val store: TripLogStore,
    private val sharing: TripLogSharing,
    private val repository: RecordingRepository,
    private val session: StateFlow<SessionState>,
    scope: CoroutineScope,
    private val onProblem: (Throwable) -> Unit,
) {
    /** The trips that have one; null until known. */
    val trips: StateFlow<Set<Long>?> get() = store.trips

    val finished: FinishedTripLogs = object : FinishedTripLogs {
        override val trips = combine(store.trips, session) { logged, state -> logged?.minus(setOfNotNull(state.currentTripId)) }
            .stateIn(scope, SharingStarted.Eagerly, null)

        override suspend fun read(tripId: Long): TripTrack? =
            if (tripId == session.value.currentTripId) null else store.read(tripId)
    }

    init {
        scope.launch {
            attempt { sharing.clear() }
            attempt { store.load() }
            combine(
                repository.recordings.filterNotNull(),
                store.trips.filterNotNull(),
                session.map { it.currentTripId }.distinctUntilChanged(),
            ) { _, logged, _ -> logged }.collect { logged ->
                if (logged.isNotEmpty()) attempt { deleteWithoutVideos(logged) }
            }
        }
    }

    /** Null if there is none. Throws if it cannot be read. */
    suspend fun read(tripId: Long): TripTrack? = store.read(tripId)

    /** Throws if that is impossible. */
    suspend fun share(track: TripTrack) = sharing.share(track)

    /** False if it is still there. */
    suspend fun delete(tripId: Long): Boolean {
        attempt { sharing.clear() }
        return store.delete(tripId)
    }

    private suspend fun deleteWithoutVideos(logged: Set<Long>) {
        // Asks the storage, because the list does not show videos that could not be saved yet.
        val withVideos = repository.tripIds()
        for (tripId in logged - withVideos) {
            if (tripId != session.value.currentTripId) delete(tripId)
        }
    }

    private suspend fun attempt(action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Would otherwise end the app, and a recording with it.
            onProblem(e)
        }
    }
}
