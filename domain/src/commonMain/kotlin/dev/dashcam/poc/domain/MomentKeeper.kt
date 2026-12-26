package dev.dashcam.poc.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What became of the moment that was saved last. */
sealed interface MomentState {
    data object Saving : MomentState

    /**
     * There is a video of it, its finished clips are kept, and it is written down for those that are not finished yet.
     */
    data class Saved(val timeMs: Long) : MomentState

    /** Nothing deletes its clips while the app runs, but the next launch might not know about it. Tried again. */
    data object Incomplete : MomentState
}

/**
 * Saves moments of the running recording, whatever is on the screen. Protecting the clips never waits for writing:
 * from [save] on nothing deletes them.
 *
 * Every function must be called on the single main thread that [scope] also runs on.
 */
class MomentKeeper(
    private val session: StateFlow<SessionState>,
    private val repository: RecordingRepository,
    private val cleanup: VideoCleanup,
    private val moments: Moments,
    private val newsStore: MomentNewsStore,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<MomentState?>(null)

    /** Null if there is nothing to say, and always without a recording. */
    val state: StateFlow<MomentState?> = _state.asStateFlow()

    private val _oneFileNews = MutableStateFlow<OneFileNews?>(null)

    /** Null until it has been read. */
    val oneFileNews: StateFlow<OneFileNews?> = _oneFileNews.asStateFlow()
    private val readingNews = scope.launch {
        val stored = newsStore.oneFileNews()
        _oneFileNews.update { it ?: stored }
    }

    private val _canTakeBackOneFile = MutableStateFlow(false)

    /**
     * All of the running recording is kept, and the last tap is the only reason. With an earlier one there is nothing
     * to take back, because that still needs the recording.
     */
    val canTakeBackOneFile: StateFlow<Boolean> = _canTakeBackOneFile.asStateFlow()

    private var securing: Job? = null

    /** Asked for after "Record" was pressed, but before there was a trip to note it for. */
    private var early: MomentCause? = null

    init {
        scope.launch { combine(repository.recordings, moments.changes) { _, _ -> }.collect { hold() } }
        scope.launch {
            var shownTripId: Long? = null
            session.map { it.currentTripId to (it.phase == Phase.Starting) }.distinctUntilChanged()
                .collect { (tripId, isStarting) ->
                    if (tripId != shownTripId) {
                        _state.value = null
                        _canTakeBackOneFile.value = false
                    }
                    shownTripId = tripId
                    if (tripId != null || !isStarting) saveEarly()
                }
        }
        scope.launch { moments.followVideos(repository, session) }
    }

    /** The time is now. Without a recording there is nothing to save. */
    fun save(cause: MomentCause) {
        val state = session.value
        val tripId = state.currentTripId
        val startMs = state.recordingStartMs
        if (tripId == null || startMs == null) {
            if (state.phase == Phase.Starting) {
                early = cause
                _state.value = MomentState.Saving
            }
            return
        }
        _canTakeBackOneFile.value = state.isOneFile && !moments.hasAny(tripId)
        val moment = moments.add(tripId, startMs + state.phase.recordedMs(), cause)
        hold()
        if (state.isOneFile) scope.launch { tellAboutOneFile() }
        securing?.cancel()
        securing = scope.launch { secure(moment) }
    }

    /** The user has been told. */
    fun confirmOneFileNews() = setOneFileNews(OneFileNews.Known)

    /** The user does not want to keep all of the running recording. Does nothing unless [canTakeBackOneFile]. */
    fun takeBackOneFile() {
        val tripId = session.value.currentTripId ?: return
        if (!_canTakeBackOneFile.value) return
        _canTakeBackOneFile.value = false
        securing?.cancel()
        _state.value = null
        setOneFileNews(OneFileNews.NotNeeded)
        // At once, so that the next tap is a new moment.
        val lockedClips = moments.takeBack(tripId)
        scope.launch {
            moments.write()
            // It can have been finished a moment ago.
            for (clipId in lockedClips) repository.setKept(clipId, false)
        }
    }

    private suspend fun tellAboutOneFile() {
        readingNews.join()
        if (_oneFileNews.value == OneFileNews.NotNeeded) setOneFileNews(OneFileNews.Due)
    }

    private fun setOneFileNews(news: OneFileNews) {
        _oneFileNews.value = news
        scope.launch { newsStore.setOneFileNews(news) }
    }

    /** Now it has a trip, or the start was given up. */
    private fun saveEarly() {
        val cause = early ?: return
        early = null
        _state.value = null
        save(cause)
    }

    /** The clips are named after this time too, and not after that of the phone, which can be ahead of the video. */
    private fun Phase.recordedMs(): Long = when (this) {
        is Phase.Recording -> elapsedMs
        is Phase.Stopping -> elapsedMs
        else -> 0
    }

    private suspend fun secure(moment: Moment) {
        show(moment, MomentState.Saving)
        val pauses = RETRY_AFTER.iterator()
        while (!isSecured()) {
            show(moment, MomentState.Incomplete)
            awaitClipOr(if (pauses.hasNext()) pauses.next() else Duration.INFINITE)
        }
        // Until there are pictures, the start can still fail, and then there is nothing.
        session.first { it.currentTripId != moment.tripId || it.phase.recordedMs() > 0 }
        show(moment, MomentState.Saved(moment.timeMs))
        delay(SHOWN_FOR)
        show(moment, null)
    }

    private suspend fun isSecured(): Boolean = coroutineScope {
        val isWritten = async { moments.write() }
        val areKept = repository.keepMoments()
        isWritten.await() && areKept
    }

    /** A new clip is a good time to try again. */
    private suspend fun awaitClipOr(pause: Duration) {
        withTimeoutOrNull(pause) { repository.recordings.drop(1).first() }
    }

    private fun show(moment: Moment, state: MomentState?) {
        if (session.value.currentTripId == moment.tripId) _state.value = state
    }

    /** What is not among the kept videos yet. Of clips that are still being written, the clean-up knows nothing. */
    private fun hold() {
        val clips = repository.recordings.value.orEmpty().filter { !it.isKept && moments.mayNeed(it) }
        cleanup.setInUse(VideoHolder.Moments, clips.mapTo(mutableSetOf()) { it.id })
    }

    private companion object {
        val RETRY_AFTER = listOf(1.seconds, 5.seconds, 30.seconds)
        val SHOWN_FOR = 5.seconds
    }
}
