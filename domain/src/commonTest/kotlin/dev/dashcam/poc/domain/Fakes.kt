package dev.dashcam.poc.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlin.time.Duration
import kotlin.time.Instant

class FakeVideoRecorder(private val calls: MutableList<String> = mutableListOf()) : VideoRecorder {
    private val channel = Channel<RecorderEvent>(Channel.UNLIMITED)
    override val events: Flow<RecorderEvent> = channel.receiveAsFlow()

    val openedConfigs = mutableListOf<CameraConfig>()
    val openCount get() = openedConfigs.size
    val zoomRatios = mutableListOf<Float>()
    var closeCount = 0
    var stopCount = 0
    val started = mutableListOf<Pair<String, Boolean>>()
    val clipLengths = mutableListOf<Duration?>()

    fun emit(event: RecorderEvent) {
        channel.trySend(event).getOrThrow()
    }

    override fun openCamera(config: CameraConfig) {
        openedConfigs += config
    }

    override fun setZoomRatio(ratio: Float) {
        zoomRatios += ratio
    }

    override fun closeCamera() {
        closeCount++
        calls += "closeCamera"
    }

    override fun start(draft: RecordingDraft, withAudio: Boolean, clipLength: Duration?) {
        clipLengths += clipLength
        started += draft.id to withAudio
        calls += "recorder.start"
    }

    val muteCalls = mutableListOf<Boolean>()

    override fun setMuted(muted: Boolean) {
        muteCalls += muted
    }

    override fun stop() {
        stopCount++
    }
}

class FakeRecordingRepository(private val calls: MutableList<String> = mutableListOf()) : RecordingRepository {
    override val recordings = MutableStateFlow<List<Recording>?>(null)
    override val lateCommits = MutableStateFlow(emptyMap<String, LateCommit>())

    var free = Long.MAX_VALUE
    var freeError: Exception? = null
    var draftError: Exception? = null
    var commitError: Exception? = null
    var commitKeepsFile = true

    /** Clips that fail or are empty while others are not. */
    val failingClips = mutableSetOf<String>()
    val emptyClips = mutableSetOf<String>()
    var recoveryCount = 0
    var onRecover: () -> Unit = {}

    /** When set, the call suspends until the test completes it. */
    var freeGate: CompletableDeferred<Unit>? = null
    var draftGate: CompletableDeferred<Unit>? = null
    var commitGate: CompletableDeferred<Unit>? = null
    var deleteGate: CompletableDeferred<Unit>? = null

    val deleted = mutableListOf<String>()

    /** False: like storage that reports freed space late. */
    var deletingFreesSpace = true
    val undeletable = mutableSetOf<String>()

    var draftCount = 0
    var freeCheckCount = 0
    val committed = mutableListOf<String>()
    val discarded = mutableListOf<String>()

    override suspend fun freeBytes(): Long {
        freeCheckCount++
        freeGate?.await()
        freeError?.let { throw it }
        return free
    }

    override suspend fun createDraft(): RecordingDraft {
        draftGate?.await()
        draftError?.let { throw it }
        calls += "createDraft"
        return RecordingDraft("draft${++draftCount}", tripId = TRIP)
    }

    override suspend fun commit(draft: RecordingDraft): Recording? {
        committed += draft.id
        commitGate?.await()
        commitError?.let { throw it }
        check(draft.id !in failingClips) { "rename failed" }
        calls += "commit"
        return if (commitKeepsFile && draft.id !in emptyClips) recording(draft.id) else null
    }

    override suspend fun discard(draft: RecordingDraft) {
        discarded += draft.id
        calls += "discard"
    }

    override suspend fun refresh() = Unit
    override suspend fun recoverInterrupted(): Int {
        recoveryCount++
        onRecover()
        return 0
    }
    override suspend fun delete(id: String) = true
    /** As the real one: false for a kept or missing video. */
    override suspend fun deleteUnlessKept(id: String): Boolean {
        val clip = recordings.value?.find { it.id == id }
        if (clip == null || clip.isKept || id in undeletable) return false
        deleted += id
        if (deletingFreesSpace) free += clip.sizeBytes
        recordings.value = recordings.value?.filter { it.id != id }
        deleteGate?.await()
        return true
    }
    override suspend fun setKept(id: String, kept: Boolean) = true
    override suspend fun thumbnail(id: String): ByteArray? = null
}

class FakeCleanupStore : CleanupStore {
    var lastAgeCheck: Instant? = null
    var spaceNews = SpaceNews.Answered

    override suspend fun lastAgeCheck() = lastAgeCheck

    override suspend fun setLastAgeCheck(time: Instant) {
        lastAgeCheck = time
    }

    override suspend fun spaceNews() = spaceNews

    override suspend fun setSpaceNews(news: SpaceNews) {
        spaceNews = news
    }
}

/** Only what clean-up changes. */
class FakeSettingsRepository(
    override val settings: MutableStateFlow<AppSettings> = MutableStateFlow(AppSettings()),
) : SettingsRepository {
    override suspend fun setDeleteAfter(period: RetentionPeriod?) {
        settings.value = settings.value.copy(deleteAfter = period)
    }

    override suspend fun setWhenFull(whenFull: WhenFull) {
        settings.value = settings.value.copy(whenFull = whenFull)
    }

    override suspend fun setRecordSound(recordSound: Boolean) = error("not expected")
    override suspend fun setVideoQuality(quality: VideoQuality) = error("not expected")
    override suspend fun setZoom(zoom: Zoom) = error("not expected")
    override suspend fun setCameraMode(mode: CameraMode) = error("not expected")
    override suspend fun setDualLayout(layout: DualLayout) = error("not expected")
    override suspend fun setClipLength(length: ClipLength) = error("not expected")
}

class FakeBackgroundCapture(private val calls: MutableList<String> = mutableListOf()) : BackgroundCapture {
    var isAvailable = true

    /** When set, [acquire] suspends until the test completes it. */
    var gate: CompletableDeferred<Unit>? = null
    val acquiredWithAudio = mutableListOf<Boolean>()
    var releaseCount = 0

    override suspend fun acquire(withAudio: Boolean): Boolean {
        acquiredWithAudio += withAudio
        calls += "acquire"
        gate?.await()
        return isAvailable
    }

    override fun release() {
        releaseCount++
        calls += "release"
    }
}

/** Of the trip that [FakeRecordingRepository] creates drafts for. */
const val TRIP = 1L

fun recording(id: String, createdAtEpochMs: Long = 0, durationMs: Long? = 1_000, sizeBytes: Long = 1_000) = Recording(
    id = id,
    tripId = createdAtEpochMs,
    createdAtEpochMs = createdAtEpochMs,
    isDateKnown = true,
    durationMs = durationMs,
    sizeBytes = sizeBytes,
    isKept = false,
)
