package dev.dashcam.poc.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** The stored logs of battery and heat. Each goes with the last video of its trip. */
class PhoneLogs(
    private val store: PhoneLogStore,
    private val sharing: PhoneLogSharing,
    repository: RecordingRepository,
    session: StateFlow<SessionState>,
    scope: CoroutineScope,
    private val onProblem: (Throwable) -> Unit,
) {
    /** The trips that have one; null until known. */
    val trips: StateFlow<Set<Long>?> get() = store.trips

    /** The files as they are. */
    val finished: FinishedLogs<String> = store.finished(session, scope, store::read)

    init {
        scope.launch {
            attempt(onProblem) { sharing.clear() }
            attempt(onProblem) { store.load() }
            store.followVideos(repository, session, onProblem) { delete(it) }
        }
    }

    /** Null if there is none. Throws if it cannot be read. */
    suspend fun read(tripId: Long): List<PhoneLogRow>? = store.read(tripId)?.let(PhoneLogCsv::parse)

    /** False if there is none. Throws if that is impossible. */
    suspend fun share(tripId: Long): Boolean {
        sharing.share(tripId, store.read(tripId) ?: return false)
        return true
    }

    /** False if it is still there. */
    suspend fun delete(tripId: Long): Boolean {
        attempt(onProblem) { sharing.clear() }
        return store.delete(tripId)
    }
}
