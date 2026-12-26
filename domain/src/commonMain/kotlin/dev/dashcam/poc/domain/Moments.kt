package dev.dashcam.poc.domain

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The marks of all saved moments. What is known here counts at once; writing it down follows, and may fail and be
 * tried again. Can be used from any thread.
 */
class Moments(private val store: MomentStore, private val onProblem: (Throwable) -> Unit) {
    private data class State(
        val byTrip: Map<Long, List<Moment>> = emptyMap(),
        /** Lines that are not on the storage yet. */
        val unwritten: Map<Long, String> = emptyMap(),
        /** Trips whose marks could not be read yet. Null while it is not even known which trips have any. */
        val unread: Set<Long>? = null,
    )

    private val state = MutableStateFlow(State())
    private val reading = Mutex()
    private val writing = Mutex()

    /** Those of each trip oldest first. */
    val byTrip: Flow<Map<Long, List<Moment>>> = state.map { it.byTrip }.distinctUntilChanged()

    /** Whenever [mayNeed] can answer differently, and sometimes more often. */
    internal val changes: Flow<Unit> = state.map { }

    /** Reads what is left to read, which is nothing after it has succeeded once. */
    suspend fun load() {
        if (state.value.unread?.isEmpty() == true) return
        reading.withLock {
            attempt(onProblem) {
                val unread = state.value.unread ?: run {
                    store.load()
                    store.trips.value.orEmpty()
                }
                state.update { it.copy(unread = unread) }
                for (tripId in unread) attempt(onProblem) { read(tripId) }
            }
        }
    }

    private suspend fun read(tripId: Long) {
        val moments = store.read(tripId)?.let { MomentCsv.parse(tripId, it) }.orEmpty()
        state.update {
            it.copy(
                // Whatever is known already began in this process, and so did its file.
                byTrip = if (moments.isEmpty()) it.byTrip else mapOf(tripId to moments) + it.byTrip,
                unread = it.unread?.minus(tripId),
            )
        }
    }

    /** A new one, or the last one of the trip if that is not over yet. */
    fun add(tripId: Long, timeMs: Long, cause: MomentCause): Moment {
        while (true) {
            val before = state.value
            val moments = before.byTrip[tripId].orEmpty()
            val last = moments.lastOrNull()
            val isOpen = last != null && timeMs <= last.untilMs
            val moment = if (isOpen) last.extendedAt(timeMs) else Moment(tripId, timeMs, cause)
            val others = if (isOpen) moments.dropLast(1) else moments
            val after = before
                .copy(byTrip = before.byTrip + (tripId to others + moment))
                .withLines(tripId, MomentCsv.saved(moment))
            if (state.compareAndSet(before, after)) return moment
        }
    }

    fun hasAny(tripId: Long): Boolean = tripId in state.value.byTrip

    /** Also true while it is not known, because then nothing may be deleted. */
    fun mayNeed(clip: Recording): Boolean {
        val state = state.value
        return state.unread?.contains(clip.tripId) != false || state.byTrip[clip.tripId].orEmpty().any { it.needs(clip) }
    }

    /**
     * Whether any moment needs [clip]. The clip must not be kept yet, and must be afterwards. That is written down
     * first, so that a moment never claims a clip that the user had kept before; a failure does not keep it from
     * being protected.
     */
    suspend fun claim(clip: Recording): Boolean {
        val isNeeded = changeEach(clip.tripId, { it.needs(clip) }) { moment ->
            if (clip.id in moment.lockedClips) null
            else moment.copy(lockedClips = moment.lockedClips + clip.id) to MomentCsv.locked(moment, clip.id)
        }
        if (isNeeded) write()
        return isNeeded
    }

    /** The user no longer wants to keep [clip], which must not be locked again. */
    suspend fun free(clip: Recording) {
        val isNeeded = changeEach(clip.tripId, { it.needs(clip) }) { moment ->
            moment.copy(freedClips = moment.freedClips + clip.id) to MomentCsv.freed(moment, clip.id)
        }
        if (isNeeded) write()
    }

    /** Forgets every moment of the trip. Returns the clips that were locked for them, and are still kept. */
    suspend fun takeBack(tripId: Long): Set<String> {
        while (true) {
            val before = state.value
            val moments = before.byTrip[tripId] ?: return emptySet()
            val after = before.copy(byTrip = before.byTrip - tripId)
                .withLines(tripId, moments.joinToString("") { MomentCsv.takenBack(it) })
            if (!state.compareAndSet(before, after)) continue
            write()
            return moments.flatMapTo(mutableSetOf()) { it.lockedClips - it.freedClips }
        }
    }

    /** False if there was nothing to change. A null from [change] leaves a moment as it is. */
    private fun changeEach(
        tripId: Long,
        isMeant: (Moment) -> Boolean,
        change: (Moment) -> Pair<Moment, String>?,
    ): Boolean {
        while (true) {
            val before = state.value
            val moments = before.byTrip[tripId].orEmpty()
            if (moments.none(isMeant)) return false
            val changes = moments.map { if (isMeant(it)) change(it) else null }
            val after = before
                .copy(byTrip = before.byTrip + (tripId to moments.mapIndexed { i, moment -> changes[i]?.first ?: moment }))
                .withLines(tripId, changes.mapNotNull { it?.second }.joinToString(""))
            if (state.compareAndSet(before, after)) return true
        }
    }

    /** Also what is added meanwhile. False if something could not be written. */
    suspend fun write(): Boolean = withContext(NonCancellable) {
        writing.withLock {
            while (state.value.unwritten.isNotEmpty()) {
                val areWritten = state.value.unwritten.map { (tripId, lines) -> write(tripId, lines) }
                if (false in areWritten) return@withLock false
            }
            true
        }
    }

    private suspend fun write(tripId: Long, lines: String): Boolean {
        var isWritten = false
        attempt(onProblem) {
            store.append(tripId, lines)
            state.update { it.withoutLines(tripId, lines) }
            isWritten = true
        }
        return isWritten
    }

    /** The marks of a trip go with its last video. Runs until cancelled. */
    internal suspend fun followVideos(repository: RecordingRepository, session: StateFlow<SessionState>) =
        store.followVideos(repository, session, onProblem) { tripId ->
            state.update { it.copy(byTrip = it.byTrip - tripId, unwritten = it.unwritten - tripId) }
            store.delete(tripId)
        }

    private fun State.withLines(tripId: Long, lines: String) =
        if (lines.isEmpty()) this else copy(unwritten = unwritten + (tripId to unwritten[tripId].orEmpty() + lines))

    /** Others can have been added while [written] was being written. */
    private fun State.withoutLines(tripId: Long, written: String): State {
        val left = unwritten[tripId].orEmpty().removePrefix(written)
        return copy(unwritten = if (left.isEmpty()) unwritten - tripId else unwritten + (tripId to left))
    }
}
