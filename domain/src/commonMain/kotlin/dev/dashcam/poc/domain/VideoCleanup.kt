package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** What clean-up has to remember across launches. */
interface CleanupStore {
    /** Null if it was never set or cannot be read. */
    suspend fun lastAgeCheck(): Instant?

    suspend fun setLastAgeCheck(time: Instant)

    suspend fun spaceNews(): SpaceNews

    suspend fun setSpaceNews(news: SpaceNews)

    /** Whether the user has been told that half of the space is kept, since that has been so. */
    suspend fun knowsHalfIsKept(): Boolean

    suspend fun setKnowsHalfIsKept(knows: Boolean)
}

/** Whether the user knows that the oldest videos are deleted when storage runs low. */
enum class SpaceNews {
    /** Not known yet whether there is anyone to tell. */
    Undecided,
    Unanswered,

    /** Or there was nothing to tell, because there were no videos yet. */
    Answered,
}

/** Exactly the videos the user is asked about. */
data class ExpiredVideos(val period: RetentionPeriod, val ids: List<String>, val sizeBytes: Long)

data class CleanupState(
    /** Waits for [VideoCleanup.confirmSpaceNews]; nothing is deleted for space until then. */
    val hasSpaceNews: Boolean = false,
    /** Waits for [VideoCleanup.confirmAge] or [VideoCleanup.postponeAge]. */
    val ageQuestion: ExpiredVideos? = null,
    /** Waits for [VideoCleanup.confirmHalfIsKept]. Kept videos can fill the storage, and then recording stops. */
    val tellsHalfIsKept: Boolean = false,
)

/** Everyone who can need a video that is not kept. */
enum class VideoHolder { Player, Moments }

/**
 * Deletes old videos, and the oldest ones when storage runs low. Whenever something is uncertain, it deletes nothing.
 *
 * It only acts while the app is visible or recording, never merely because the process runs. Every
 * function must be called on the single main thread that [scope] also runs on.
 */
class VideoCleanup(
    private val repository: RecordingRepository,
    private val settings: SettingsRepository,
    private val store: CleanupStore,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val timeZone: () -> TimeZone = { TimeZoneContext.System.currentTimeZone() },
    /**
     * Videos in use elsewhere in the app. They never go for their age, and for space only after the others,
     * but before the running trip. Null while that is not known; nothing goes for its age then.
     */
    private val neededVideos: StateFlow<Set<String>?> = MutableStateFlow(emptySet()),
) {
    private val _state = MutableStateFlow(CleanupState())
    val state: StateFlow<CleanupState> = _state.asStateFlow()

    /** One clean-up at a time. */
    private val mutex = Mutex()
    private val heldIds = mutableMapOf<VideoHolder, Set<String>>()
    private var visibleJob: Job? = null
    private var lastVisibleRun: Instant? = null

    /** "Not now" counts until the next launch. */
    private var isAgePostponed = false

    /** Protects videos from deletion as long as [holder] needs them. Replaces what it held before. */
    fun setInUse(holder: VideoHolder, ids: Set<String>) {
        heldIds[holder] = ids
    }

    fun setAppVisible(visible: Boolean) {
        visibleJob?.cancel()
        if (!visible) return
        visibleJob = scope.launch {
            val videos = repository.recordings.filterNotNull().first()
            decideSpaceNews(hasVideos = videos.isNotEmpty())
            launch { repository.recordings.filterNotNull().collect(::decideHalfIsKept) }
            neededVideos.filterNotNull().first()
            val now = clock.now()
            val isRecent = lastVisibleRun?.let { now - it in ZERO_TO_ONE_HOUR } ?: false
            if (isRecent) return@launch
            lastVisibleRun = now
            runByAge()
        }
    }

    /** Does nothing unless the user has set a period. */
    suspend fun runByAge() {
        mutex.withLock {
            val period = settings.settings.value.deleteAfter ?: return
            val now = clock.now()
            val expired = find(period, now) ?: return
            // A video in use counts here: once it is free, the check must still be due.
            val hasExpired = find(period, now, inUse = emptySet())?.ids.orEmpty().isNotEmpty()
            val check = ageCheck(now, store.lastAgeCheck(), hasExpired)
            // An earlier question may come from a clock that has been corrected since.
            ask(expired.takeIf { check == AgeCheck.Ask && !isAgePostponed && it.ids.isNotEmpty() })
            when (check) {
                AgeCheck.Ask -> Unit
                AgeCheck.Skip -> store.setLastAgeCheck(now)
                AgeCheck.Run -> {
                    store.setLastAgeCheck(now)
                    delete(period, expired.ids)
                }
            }
        }
    }

    /** What [period] would delete now, or more if some may still be needed. Throws if the videos cannot be listed. */
    suspend fun findExpired(period: RetentionPeriod): ExpiredVideos {
        if (repository.recordings.value == null) repository.refresh()
        return checkNotNull(find(period, clock.now(), neededVideos.value.orEmpty() + inUse())) { "The videos are not loaded" }
    }

    /**
     * Saves [period], null for never, and deletes the videos the user has agreed to. Returns how
     * many of them could not be deleted.
     */
    suspend fun changePeriod(period: RetentionPeriod?, agreed: ExpiredVideos? = null): Int {
        require(agreed == null || agreed.period == period)
        // Before waiting for a running clean-up, which this must stop.
        settings.setDeleteAfter(period)
        return mutex.withLock {
            ask(null)
            if (period != null) store.setLastAgeCheck(clock.now())
            if (agreed == null) 0 else deleteAgreed(agreed)
        }
    }

    /** [shown] is what the user has seen when agreeing. */
    fun confirmAge(shown: ExpiredVideos) {
        ask(null)
        scope.launch {
            mutex.withLock {
                store.setLastAgeCheck(clock.now())
                deleteAgreed(shown)
            }
        }
    }

    fun postponeAge() {
        ask(null)
        isAgePostponed = true
    }

    /** The period after which [clip] will be deleted soon once it is no longer kept; null if it is not old. */
    fun periodPassedBy(clip: Recording): RetentionPeriod? {
        val period = settings.settings.value.deleteAfter ?: return null
        val now = clock.now()
        val expired = expiredClips(listOf(clip.copy(isKept = false)), period.cutoff(now, timeZone()), now, emptySet())
        return period.takeIf { expired.isNotEmpty() }
    }

    /**
     * If less than [below] is free, deletes the oldest videos until [until] should be free, if the
     * user lets it and [isWorthIt] says so for what was free and what can be deleted at most,
     * including what already was. It is asked again whenever a video could not be deleted.
     *
     * It relies on the file sizes: storage may report freed space late, and looking again after
     * each video could delete far too many. After a cancellation, the video that is just being
     * deleted still counts, and no other follows.
     */
    suspend fun makeRoom(
        below: Long,
        until: Long,
        runningTripId: Long?,
        isWorthIt: (freeBytes: Long, deletableBytes: Long) -> Boolean,
        onDeleted: (Recording) -> Unit,
    ) {
        mutex.withLock {
            if (!mayMakeRoom()) return
            val freeBytes = repository.freeBytes()
            val candidates = clipsForSpace(runningTripId)
            var deletable = candidates.sumOf { it.sizeBytes }
            if (freeBytes >= below || !isWorthIt(freeBytes, deletable)) return
            var missing = until - freeBytes
            for (clip in candidates) {
                currentCoroutineContext().ensureActive()
                if (missing <= 0 || !mayMakeRoom()) return
                val isDeleted = clip.id !in inUse() && withContext(NonCancellable) {
                    repository.deleteUnlessKept(clip.id).also { if (it) onDeleted(clip) }
                }
                if (isDeleted) {
                    missing -= clip.sizeBytes
                } else {
                    deletable -= clip.sizeBytes
                    if (!isWorthIt(freeBytes, deletable)) return
                }
            }
        }
    }

    /** Why deleting did not help although the user allows it; null if there is nothing to say. */
    suspend fun spaceObstacle(): SpaceObstacle? {
        val clips = repository.recordings.value.orEmpty()
        return when {
            !mayMakeRoom() || clips.isEmpty() -> null
            clips.all { it.isKept } -> SpaceObstacle.OnlyKeptLeft
            clipsForSpace(runningTripId = null).isNotEmpty() -> SpaceObstacle.TooLittleToGain
            else -> null
        }
    }

    private fun clipsForSpace(runningTripId: Long?) =
        clipsForSpace(
            repository.recordings.value.orEmpty(),
            runningTripId,
            clock.now(),
            inUse(),
            neededVideos.value.orEmpty(),
        )

    suspend fun setWhenFull(whenFull: WhenFull) {
        settings.setWhenFull(whenFull)
        // Whoever chooses this knows about it.
        confirmSpaceNews()
    }

    suspend fun confirmSpaceNews() {
        store.setSpaceNews(SpaceNews.Answered)
        _state.value = _state.value.copy(hasSpaceNews = false)
    }

    private suspend fun decideSpaceNews(hasVideos: Boolean) {
        if (store.spaceNews() == SpaceNews.Undecided) {
            store.setSpaceNews(if (hasVideos) SpaceNews.Unanswered else SpaceNews.Answered)
        }
        _state.value = _state.value.copy(hasSpaceNews = store.spaceNews() == SpaceNews.Unanswered)
    }

    suspend fun confirmHalfIsKept() {
        store.setKnowsHalfIsKept(true)
        _state.value = _state.value.copy(tellsHalfIsKept = false)
    }

    private suspend fun decideHalfIsKept(clips: List<Recording>) {
        val isHalfKept = try {
            isHalfKept(clips, repository.freeBytes())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next change of the videos is another occasion.
            return
        }
        if (!isHalfKept) store.setKnowsHalfIsKept(false)
        _state.value = _state.value.copy(tellsHalfIsKept = isHalfKept && !store.knowsHalfIsKept())
    }

    private suspend fun mayMakeRoom() =
        settings.settings.value.whenFull == WhenFull.DeleteOldest && store.spaceNews() == SpaceNews.Answered

    private fun ask(question: ExpiredVideos?) {
        _state.value = _state.value.copy(ageQuestion = question)
    }

    /** Null while the videos, or which of them are needed, are not known. */
    private fun find(period: RetentionPeriod, now: Instant, inUse: Set<String>? = neededOrInUse()): ExpiredVideos? {
        val clips = repository.recordings.value ?: return null
        if (inUse == null) return null
        val expired = expiredClips(clips, period.cutoff(now, timeZone()), now, inUse)
        return ExpiredVideos(period, expired.map { it.id }, expired.sumOf { it.sizeBytes })
    }

    /** The clock may have been corrected since the question, so only what is still old goes. */
    private suspend fun deleteAgreed(agreed: ExpiredVideos): Int {
        val old = find(agreed.period, clock.now())?.ids.orEmpty().toSet()
        return delete(agreed.period, agreed.ids.filter { it in old })
    }

    /** Looks again before each one, because the user can change the setting or open a video meanwhile. */
    private suspend fun delete(period: RetentionPeriod, ids: List<String>): Int = ids.count { id ->
        settings.settings.value.deleteAfter == period &&
            neededOrInUse()?.contains(id) == false &&
            !repository.deleteUnlessKept(id) &&
            isStillUnkept(id)
    }

    /** Otherwise it was no failure: somebody kept or deleted it first. */
    private fun isStillUnkept(id: String) = repository.recordings.value.orEmpty().any { it.id == id && !it.isKept }

    private fun inUse(): Set<String> = heldIds.values.flatten().toSet()

    private fun neededOrInUse(): Set<String>? = neededVideos.value?.plus(inUse())

    private companion object {
        val ZERO_TO_ONE_HOUR = 0.hours..1.hours
    }
}
