package dev.dashcam.poc.domain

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
)

/** Everyone who can need a video that is not kept. */
enum class VideoHolder { Player }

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
            val check = ageCheck(now, store.lastAgeCheck(), hasExpired = expired.ids.isNotEmpty())
            // An earlier question may come from a clock that has been corrected since.
            ask(expired.takeIf { check == AgeCheck.Ask && !isAgePostponed })
            when (check) {
                AgeCheck.Ask -> Unit
                AgeCheck.Skip -> store.setLastAgeCheck(now)
                AgeCheck.Run -> {
                    store.setLastAgeCheck(now)
                    delete(expired)
                }
            }
        }
    }

    /** What [period] would delete now. Throws if the videos cannot be listed. */
    suspend fun findExpired(period: RetentionPeriod): ExpiredVideos {
        if (repository.recordings.value == null) repository.refresh()
        return checkNotNull(find(period, clock.now())) { "The videos are not loaded" }
    }

    /**
     * Saves [period], null for never, and deletes the videos the user has agreed to. Returns how
     * many of them could not be deleted.
     */
    suspend fun changePeriod(period: RetentionPeriod?, agreed: ExpiredVideos? = null): Int = mutex.withLock {
        require(agreed == null || agreed.period == period)
        ask(null)
        if (period != null) store.setLastAgeCheck(clock.now())
        settings.setDeleteAfter(period)
        if (agreed == null) 0 else delete(agreed)
    }

    fun confirmAge() {
        val question = takeQuestion() ?: return
        scope.launch {
            mutex.withLock {
                store.setLastAgeCheck(clock.now())
                delete(question)
            }
        }
    }

    fun postponeAge() {
        if (takeQuestion() != null) isAgePostponed = true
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
     * user lets it and [isWorthIt] says so for what is free and what could be deleted at most.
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
        onDeleted: () -> Unit,
    ) {
        mutex.withLock {
            if (!mayMakeRoom()) return
            val freeBytes = repository.freeBytes()
            val candidates = clipsForSpace(runningTripId)
            if (freeBytes >= below || !isWorthIt(freeBytes, candidates.sumOf { it.sizeBytes })) return
            var missing = until - freeBytes
            for (clip in candidates) {
                currentCoroutineContext().ensureActive()
                if (missing <= 0 || !mayMakeRoom()) return
                if (clip.id in inUse()) continue
                withContext(NonCancellable) {
                    if (repository.deleteUnlessKept(clip.id)) {
                        missing -= clip.sizeBytes
                        onDeleted()
                    }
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
        clipsForSpace(repository.recordings.value.orEmpty(), runningTripId, clock.now(), inUse())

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

    private suspend fun mayMakeRoom() =
        settings.settings.value.whenFull == WhenFull.DeleteOldest && store.spaceNews() == SpaceNews.Answered

    private fun ask(question: ExpiredVideos?) {
        _state.value = _state.value.copy(ageQuestion = question)
    }

    private fun takeQuestion(): ExpiredVideos? = _state.value.ageQuestion.also { ask(null) }

    /** Null while the videos are not loaded. */
    private fun find(period: RetentionPeriod, now: Instant): ExpiredVideos? {
        val clips = repository.recordings.value ?: return null
        val expired = expiredClips(clips, period.cutoff(now, timeZone()), now, inUse())
        return ExpiredVideos(period, expired.map { it.id }, expired.sumOf { it.sizeBytes })
    }

    /** Looks again before each one, because the user can change the setting or open a video meanwhile. */
    private suspend fun delete(videos: ExpiredVideos): Int = videos.ids.count { id ->
        settings.settings.value.deleteAfter == videos.period &&
            id !in inUse() &&
            !repository.deleteUnlessKept(id)
    }

    private fun inUse(): Set<String> = heldIds.values.flatten().toSet()

    private companion object {
        val ZERO_TO_ONE_HOUR = 0.hours..1.hours
    }
}
