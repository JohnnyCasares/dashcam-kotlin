package dev.dashcam.poc.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
}

/** Exactly the videos the user is asked about. */
data class ExpiredVideos(val period: RetentionPeriod, val ids: List<String>, val sizeBytes: Long)

data class CleanupState(
    /** Waits for [VideoCleanup.confirmAge] or [VideoCleanup.postponeAge]. */
    val ageQuestion: ExpiredVideos? = null,
)

/** Everyone who can need a video that is not kept. */
enum class VideoHolder { Player }

/**
 * Deletes old videos. Whenever something is uncertain, it deletes nothing.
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
            repository.recordings.first { it != null }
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
            _state.value = CleanupState(ageQuestion = expired.takeIf { check == AgeCheck.Ask && !isAgePostponed })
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
        _state.value = CleanupState()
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

    private fun takeQuestion(): ExpiredVideos? =
        _state.value.ageQuestion.also { _state.value = _state.value.copy(ageQuestion = null) }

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
