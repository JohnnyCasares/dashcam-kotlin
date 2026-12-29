package dev.dashcam.poc.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** The stored logs of the impact test. Each goes with the last video of its trip; the totals stay. */
class ImpactLogs(
    private val store: ImpactLogStore,
    private val totalsStore: ImpactTotalsStore,
    private val sharing: ImpactLogSharing,
    source: AccelerationSource,
    repository: RecordingRepository,
    session: StateFlow<SessionState>,
    scope: CoroutineScope,
    private val onProblem: (Throwable) -> Unit,
) {
    /** The trips that have one; null until known. */
    val trips: StateFlow<Set<Long>?> get() = store.trips

    /** The files as they are. */
    val finished: FinishedLogs<String> = store.finished(session, scope, store::read)

    val totals: StateFlow<ImpactTotals> get() = totalsStore.totals

    /** False if the phone has no sensor for it. */
    val canTest: Boolean = source.sensor != null

    init {
        scope.launch {
            attempt(onProblem) { sharing.clear() }
            attempt(onProblem) { store.load() }
            store.followVideos(repository, session, onProblem) { delete(it) }
        }
    }

    /** Whether there are so many logs that no more values are written. Throws if storage is unavailable. */
    suspend fun isFull(): Boolean = store.sizeBytes() >= ImpactTest.MAX_BYTES

    fun clearTotals() = totalsStore.clear()

    /** Null if there is none. Throws if it cannot be read. */
    suspend fun read(tripId: Long): List<ImpactLogRow>? = store.read(tripId)?.let(ImpactLogCsv::parse)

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
