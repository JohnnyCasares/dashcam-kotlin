package dev.dashcam.poc.domain

import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow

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

    /** Whether each of [started] began muted. */
    val startedMuted = mutableListOf<Boolean>()

    override fun start(draft: RecordingDraft, withAudio: Boolean, isMuted: Boolean, clipLength: Duration?) {
        startedMuted += isMuted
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

    /** How long after the trip the next draft begins. */
    var nextStartMs = 0L
    var freeCheckCount = 0
    val committed = mutableListOf<String>()
    val discarded = mutableListOf<String>()

    override suspend fun freeBytes(): Long {
        freeCheckCount++
        freeGate?.await()
        freeError?.let { throw it }
        return free
    }

    /** Of videos that are not in the list. */
    var unlistedTrips = emptySet<Long>()
    var tripIdsError: Exception? = null

    override suspend fun tripIds(): Set<Long> {
        tripIdsError?.let { throw it }
        return recordings.value.orEmpty().mapTo(mutableSetOf()) { it.tripId } + unlistedTrips
    }

    override suspend fun createDraft(tripId: Long?): RecordingDraft {
        draftGate?.await()
        draftError?.let { throw it }
        calls += "createDraft"
        return RecordingDraft("draft${++draftCount}", tripId ?: TRIP, startMs = (tripId ?: TRIP) + nextStartMs)
    }

    var onCommit: (String) -> Unit = {}

    override suspend fun commit(draft: RecordingDraft): Recording? {
        onCommit(draft.id)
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
    val keptChanges = mutableListOf<Pair<String, Boolean>>()
    override suspend fun setKept(id: String, kept: Boolean): Boolean {
        keptChanges += id to kept
        return true
    }

    var keepMomentsCount = 0
    var onKeepMoments: suspend () -> Boolean = { true }
    override suspend fun keepMoments(): Boolean {
        keepMomentsCount++
        return onKeepMoments()
    }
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

    var knowsHalfIsKept = false

    override suspend fun knowsHalfIsKept() = knowsHalfIsKept

    override suspend fun setKnowsHalfIsKept(knows: Boolean) {
        knowsHalfIsKept = knows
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
    override suspend fun setLogTrips(logTrips: Boolean) = error("not expected")
    override suspend fun setLogPhone(logPhone: Boolean) = error("not expected")
    override suspend fun setTestsImpacts(testsImpacts: Boolean) = error("not expected")
    override suspend fun setVideoQuality(quality: VideoQuality) = error("not expected")
    override suspend fun setZoom(zoom: Zoom) = error("not expected")
    override suspend fun setCameraMode(mode: CameraMode) = error("not expected")
    override suspend fun setDualLayout(layout: DualLayout) = error("not expected")
    override suspend fun setClipLength(length: ClipLength) = error("not expected")
    override suspend fun setPictureRate(rate: PictureRate) = error("not expected")
    override suspend fun setCoolChoice(choice: CoolChoice) = error("not expected")
    override suspend fun setDarkensScreen(darkensScreen: Boolean) = error("not expected")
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

class FakeLocationSource : LocationSource {
    var error: Exception? = null
    val requests = mutableListOf<Boolean>()
    var isCollected = false
    private var wantedIntervalMs: StateFlow<Long>? = null
    override val intervalMs get() = wantedIntervalMs?.value
    private var channel = Channel<LocationUpdate>(Channel.UNLIMITED)

    override fun isTurnedOn() = true

    override fun updates(tripId: Long, isPrecise: Boolean, intervalMs: StateFlow<Long>): Flow<LocationUpdate> = flow {
        requests += isPrecise
        error?.let { throw it }
        channel = Channel(Channel.UNLIMITED)
        isCollected = true
        wantedIntervalMs = intervalMs
        try {
            emitAll(channel.receiveAsFlow())
        } finally {
            isCollected = false
            wantedIntervalMs = null
        }
    }

    /** This phone has nothing to ask. */
    fun end() {
        channel.trySend(LocationUpdate.Unavailable).getOrThrow()
        channel.close()
    }

    fun emit(update: LocationUpdate) {
        channel.trySend(update).getOrThrow()
    }

    /** Ends as if the phone had failed. */
    fun fail(cause: Exception) {
        channel.close(cause)
    }
}

/** Keeps the logs in memory, with the same rules. */
class FakeTripLogStore : TripLogStore {
    override val trips = MutableStateFlow<Set<Long>?>(null)
    val logs = mutableMapOf<Long, TripTrack>()
    var error: Throwable? = null
    var appendGate: CompletableDeferred<Unit>? = null
    var appendCount = 0

    override suspend fun load() {
        trips.value = logs.keys.toSet()
    }

    override suspend fun append(tripId: Long, track: TripTrack, isContinued: Boolean) {
        appendCount++
        appendGate?.await()
        error?.let { throw it }
        val before = logs[tripId]?.segments.orEmpty()
        logs[tripId] = TripTrack(
            if (isContinued && before.isNotEmpty()) {
                before.dropLast(1) + listOf(before.last() + track.segments.first()) + track.segments.drop(1)
            } else {
                before + track.segments.map { it.toList() }
            },
        )
        load()
    }

    override suspend fun read(tripId: Long) = logs[tripId]

    override suspend fun delete(tripId: Long): Boolean {
        logs -= tripId
        load()
        return true
    }
}

/** Keeps the lines in memory, with the same rules. */
class FakeMomentStore : MomentStore {
    override val trips = MutableStateFlow<Set<Long>?>(null)
    val files = mutableMapOf<Long, String>()
    var writeError: Throwable? = null
    var writeGate: CompletableDeferred<Unit>? = null
    var writeCount = 0
    var listError: Throwable? = null
    val unreadable = mutableSetOf<Long>()

    override suspend fun load() {
        listError?.let { throw it }
        trips.value = files.keys.toSet()
    }

    override suspend fun append(tripId: Long, lines: String) {
        writeCount++
        writeGate?.await()
        writeError?.let { throw it }
        files[tripId] = files[tripId].orEmpty() + lines
        if (trips.value != null) load()
    }

    override suspend fun read(tripId: Long): String? {
        check(tripId !in unreadable) { "cannot read" }
        return files[tripId]
    }

    override suspend fun delete(tripId: Long): Boolean {
        files -= tripId
        load()
        return true
    }
}

class FakeMomentNewsStore(var stored: OneFileNews = OneFileNews.NotNeeded) : MomentNewsStore {
    var readGate: CompletableDeferred<Unit>? = null

    override suspend fun oneFileNews(): OneFileNews {
        readGate?.await()
        return stored
    }

    override suspend fun setOneFileNews(news: OneFileNews) {
        stored = news
    }
}

class FakeTripLogSharing : TripLogSharing {
    var clearCount = 0

    override suspend fun share(track: TripTrack) = error("not expected")

    override suspend fun clear() {
        clearCount++
    }
}

class FakePermissionGateway(var state: PermissionState) : PermissionGateway {
    override fun current() = state
    override suspend fun request(permissions: Set<AppPermission>) = error("not expected")
    override fun openAppSettings() = error("not expected")
}

fun point(
    timeMs: Long,
    latitude: Double = 25.0,
    longitude: Double = -80.0,
    speed: Float? = 20f,
    accuracy: Float? = 5f,
) = TrackPoint(timeMs, latitude, longitude, speed, accuracy)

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

class FakeCameraCapabilities : CameraCapabilities {
    val lowRates = mutableMapOf(CameraMode.RearOnly to LowPictureRate(15), CameraMode.FrontAndRear to LowPictureRate(10))
    var error: Throwable? = null

    /** When set, an answer about the rate suspends until the test completes it. */
    var gate: CompletableDeferred<Unit>? = null

    val asked = mutableListOf<Pair<CameraMode, Zoom>>()

    override suspend fun lowPictureRate(mode: CameraMode, zoom: Zoom): LowPictureRate? {
        asked += mode to zoom
        gate?.await()
        error?.let { throw it }
        return lowRates[mode]
    }

    override suspend fun supportedQualities(mode: CameraMode) = error("not expected")
    override suspend fun supportsFrontAndRear() = error("not expected")
    override fun retryLowPictureRate() = error("not expected")
}

class FakePhoneMonitor : PhoneMonitor {
    override val description = PhoneDescription("Test phone", "Android 16", "6.2")
    var now = 0L
    var figures = PhoneFigures(batteryPercent = 80, temperature = 30f, power = PowerSource.Battery, isCharging = false)
    var error: Throwable? = null

    /** When set, reading suspends until the test completes it. */
    var gate: CompletableDeferred<Unit>? = null
    var readCount = 0
    var heatCount = 0
    private val changes = MutableSharedFlow<PhoneLogEvent>(extraBufferCapacity = 10)
    val listeners get() = changes.subscriptionCount.value

    override fun timeMs(tripId: Long) = now

    override suspend fun read(): PhoneFigures {
        readCount++
        gate?.await()
        error?.let { throw it }
        return figures
    }

    var answersAboutHeat = true

    /** From the same [figures], always newly taken. */
    override suspend fun readHeat(): HeatReading? {
        heatCount++
        error?.let { throw it }
        if (!answersAboutHeat) return null
        return HeatReading(
            now,
            figures.heat,
            figures.headroom?.let { Measurement(it, now) },
            figures.temperature?.let { Measurement(it, now) },
        )
    }

    override suspend fun headroomLimits() = emptyMap<HeatStatus, Float>()

    override fun events(): Flow<PhoneLogEvent> = changes

    fun report(event: PhoneLogEvent) = check(changes.tryEmit(event))
}

class FakeCameraMonitor : CameraMonitor {
    override val finishedClips = MutableSharedFlow<ClipFigures>(extraBufferCapacity = 10)
    override var sizes = StreamSizes(PictureSize(1920, 1080), PictureSize(1280, 720))
    var figures = CameraFigures(PreviewUse.Drawn, pictures = 0)

    override fun read() = figures
}

/** Keeps the logs in memory, with the same rules. */
class FakePhoneLogStore : PhoneLogStore {
    override val trips = MutableStateFlow<Set<Long>?>(null)
    val logs = mutableMapOf<Long, String>()
    var error: Throwable? = null

    override suspend fun load() {
        trips.value = logs.keys.toSet()
    }

    override suspend fun append(tripId: Long, head: String, rows: String) {
        error?.let { throw it }
        logs[tripId] = (logs[tripId] ?: head) + rows
        load()
    }

    override suspend fun read(tripId: Long) = logs[tripId]

    override suspend fun delete(tripId: Long): Boolean {
        logs -= tripId
        load()
        return true
    }
}

/** Gives what the test sends, and knows whether anybody listens. */
class FakeAccelerationSource(
    override val sensor: AccelerationSensor? = AccelerationSensor("Test sensor", range = 16f),
) : AccelerationSource {
    private var channel = Channel<Acceleration>(Channel.UNLIMITED)
    var error: Throwable? = null
    var listeners = 0
        private set

    override fun values(): Flow<Acceleration> = flow {
        error?.let { throw it }
        channel = Channel(Channel.UNLIMITED)
        listeners++
        try {
            emitAll(channel.receiveAsFlow())
        } finally {
            listeners--
        }
    }

    fun send(values: List<Acceleration>) = values.forEach { channel.trySend(it) }

    fun fail(error: Throwable) {
        channel.close(error)
    }

    override fun timeMs(tripId: Long, timeNs: Long) = tripId + timeNs / 1_000_000
}

/** Keeps the logs in memory, with the same rules. */
class FakeImpactLogStore : ImpactLogStore {
    override val trips = MutableStateFlow<Set<Long>?>(null)
    val logs = mutableMapOf<Long, String>()
    var error: Throwable? = null

    /** Of other trips. */
    var otherBytes = 0L
    var appendCount = 0

    override suspend fun load() {
        trips.value = logs.keys.toSet()
    }

    override suspend fun append(tripId: Long, head: String, lines: String) {
        error?.let { throw it }
        appendCount++
        logs[tripId] = (logs[tripId] ?: head) + lines
        load()
    }

    override suspend fun read(tripId: Long) = logs[tripId]
    override suspend fun sizeBytes(): Long = otherBytes + logs.values.sumOf { it.length }

    override suspend fun delete(tripId: Long): Boolean {
        logs -= tripId
        load()
        return true
    }
}

class FakeImpactTotals : ImpactTotalsStore {
    override val totals = MutableStateFlow(ImpactTotals())

    override fun add(listenedMs: Long, reactions: Int) {
        totals.value = ImpactTotals(totals.value.listenedMs + listenedMs, totals.value.reactions + reactions)
    }

    override fun clear() {
        totals.value = ImpactTotals()
    }
}

fun clipFigures(number: Int, tripId: Long = TRIP, gapBeforeMs: Long? = if (number == 1) null else 33) = ClipFigures(
    tripId = tripId,
    number = number,
    startMs = (number - 1) * 60_000L,
    lengthMs = 59_967,
    clockMs = 59_970,
    gapBeforeMs = gapBeforeMs,
    pictures = 1_800,
    longPauses = 0,
    longestPauseMs = 34,
)
