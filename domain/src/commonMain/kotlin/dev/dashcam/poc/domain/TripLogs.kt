package dev.dashcam.poc.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The stored logs. A log goes with the last video of its trip: as long as one is left, or is still being
 * saved, the whole log stays.
 */
class TripLogs(
    private val store: TripLogStore,
    private val sharing: TripLogSharing,
    repository: RecordingRepository,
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
            attempt(onProblem) { sharing.clear() }
            attempt(onProblem) { store.load() }
            store.followVideos(repository, session, onProblem) { delete(it) }
        }
    }

    /** Null if there is none. Throws if it cannot be read. */
    suspend fun read(tripId: Long): TripTrack? = store.read(tripId)

    /** Throws if that is impossible. */
    suspend fun share(track: TripTrack) = sharing.share(track)

    /** False if it is still there. */
    suspend fun delete(tripId: Long): Boolean {
        attempt(onProblem) { sharing.clear() }
        return store.delete(tripId)
    }
}
