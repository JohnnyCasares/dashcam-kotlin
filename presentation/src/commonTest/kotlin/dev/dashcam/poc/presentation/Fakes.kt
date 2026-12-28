package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.Acceleration
import dev.dashcam.poc.domain.AccelerationSensor
import dev.dashcam.poc.domain.AccelerationSource
import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.BackgroundCapture
import dev.dashcam.poc.domain.CameraCapabilities
import dev.dashcam.poc.domain.CameraConfig
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.CleanupStore
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.domain.CoolChoice
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.ImpactLogSharing
import dev.dashcam.poc.domain.ImpactLogStore
import dev.dashcam.poc.domain.ImpactLogs
import dev.dashcam.poc.domain.ImpactTotals
import dev.dashcam.poc.domain.ImpactTotalsStore
import dev.dashcam.poc.domain.LateCommit
import dev.dashcam.poc.domain.LocationSource
import dev.dashcam.poc.domain.LocationUpdate
import dev.dashcam.poc.domain.LowPictureRate
import dev.dashcam.poc.domain.MomentKeeper
import dev.dashcam.poc.domain.MomentNewsStore
import dev.dashcam.poc.domain.MomentStore
import dev.dashcam.poc.domain.Moments
import dev.dashcam.poc.domain.OneFileNews
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import dev.dashcam.poc.domain.PhoneLogSharing
import dev.dashcam.poc.domain.PhoneLogStore
import dev.dashcam.poc.domain.PhoneLogs
import dev.dashcam.poc.domain.PictureRate
import dev.dashcam.poc.domain.RecordedSound
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RecordingDraft
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.RetentionPeriod
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.SettingsRepository
import dev.dashcam.poc.domain.SpaceNews
import dev.dashcam.poc.domain.TripLogSharing
import dev.dashcam.poc.domain.TripLogStore
import dev.dashcam.poc.domain.TripLogger
import dev.dashcam.poc.domain.TripLogs
import dev.dashcam.poc.domain.TripTrack
import dev.dashcam.poc.domain.VideoCleanup
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.VideoRecorder
import dev.dashcam.poc.domain.WhenFull
import dev.dashcam.poc.domain.Zoom
import dev.dashcam.poc.domain.ZoomCapabilities
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

/** A camera that works at once. */
class FakeVideoRecorder : VideoRecorder {
    private val channel = Channel<RecorderEvent>(Channel.UNLIMITED)
    override val events: Flow<RecorderEvent> = channel.receiveAsFlow()
    var isOpen = false
    var openCount = 0
    var lastConfig: CameraConfig? = null

    /** Null: it is still opening. */
    var openResult: RecorderEvent? =
        RecorderEvent.CameraReady(ZoomCapabilities(min = 1f, max = 10f, hasWideLens = true))
    val zoomRatios = mutableListOf<Float>()
    var recordingWithAudio: Boolean? = null
    private var draftId = ""

    override fun openCamera(config: CameraConfig) {
        isOpen = true
        openCount++
        lastConfig = config
        val ready = openResult as? RecorderEvent.CameraReady
        val result = ready?.copy(
            picturesPerSecond = 15.takeIf { config.pictureRate == PictureRate.Low },
            usesBothCameras = config.dualLayout != null,
        ) ?: openResult
        this.result = result
        if (!isSlow) answer()
    }

    /** Opening the camera gives no result before [answer]. */
    var isSlow = false
    private var result: RecorderEvent? = null

    fun answer() {
        result?.let(channel::trySend)
    }

    override fun setZoomRatio(ratio: Float) {
        zoomRatios += ratio
    }

    override fun closeCamera() {
        isOpen = false
    }

    override fun start(draft: RecordingDraft, withAudio: Boolean, isMuted: Boolean, clipLength: Duration?) {
        draftId = draft.id
        recordingWithAudio = withAudio
        channel.trySend(RecorderEvent.Started(draft.id, if (withAudio) RecordedSound.On else RecordedSound.NoTrack))
    }

    fun progress(durationMs: Long) {
        val sound = if (recordingWithAudio == true) RecordedSound.On else RecordedSound.NoTrack
        channel.trySend(RecorderEvent.Progress(draftId, durationMs, sound))
    }

    override fun setMuted(muted: Boolean) {
        if (recordingWithAudio != true) return
        val sound = if (muted) RecordedSound.Muted else RecordedSound.On
        channel.trySend(RecorderEvent.Progress(draftId, durationMs = 0, sound))
    }

    override fun stop() = finish(FinishCause.Requested)

    fun finish(cause: FinishCause, isReopening: Boolean = false) {
        if (isReopening) channel.trySend(RecorderEvent.CameraReopens)
        channel.trySend(RecorderEvent.Finished(draftId, cause))
    }
}

class FakeRecordingRepository : RecordingRepository {
    override val recordings = MutableStateFlow<List<Recording>?>(null)
    override val lateCommits = MutableStateFlow(emptyMap<String, LateCommit>())
    var stored = listOf<Recording>()
    var refreshError: Exception? = null

    /** Holds a refresh up until it is completed. */
    var refreshGate: CompletableDeferred<Unit>? = null
    var deleteSucceeds = true
    var setKeptSucceeds = true
    val undeletable = mutableSetOf<String>()
    var free: Long? = Long.MAX_VALUE
    val deleted = mutableListOf<String>()

    override suspend fun refresh() {
        refreshGate?.await()
        refreshError?.let { throw it }
        recordings.value = stored
    }

    override suspend fun delete(id: String): Boolean {
        deleted += id
        if (deleteSucceeds) {
            stored = stored.filter { it.id != id }
            recordings.value = stored
        }
        return deleteSucceeds
    }

    override suspend fun deleteUnlessKept(id: String): Boolean {
        val clip = stored.find { it.id == id }
        if (clip == null || clip.isKept || id in undeletable) return false
        return delete(id)
    }

    override suspend fun setKept(id: String, kept: Boolean): Boolean {
        if (!setKeptSucceeds) return false
        stored = stored.map { if (it.id == id) it.copy(isKept = kept) else it }
        recordings.value = stored
        return true
    }

    override suspend fun keepMoments() = true

    override suspend fun tripIds() = stored.mapTo(mutableSetOf()) { it.tripId }
    override suspend fun createDraft(tripId: Long?) = RecordingDraft("draft", tripId = 1)
    override suspend fun commit(draft: RecordingDraft) = recording(draft.id)
    override suspend fun discard(draft: RecordingDraft) = Unit
    override suspend fun recoverInterrupted() = 0
    override suspend fun thumbnail(id: String) = id.encodeToByteArray()
    override suspend fun freeBytes(): Long = free ?: throw IllegalStateException("no storage")
}

class FakePermissionGateway(var state: PermissionState) : PermissionGateway {
    var answer = state
    val requests = mutableListOf<Set<AppPermission>>()
    var settingsOpened = 0

    override fun current() = state

    override suspend fun request(permissions: Set<AppPermission>): PermissionState {
        requests += permissions
        state = answer
        return state
    }

    override fun openAppSettings() {
        settingsOpened++
    }
}

fun permissions(
    camera: PermissionStatus = PermissionStatus.Granted,
    microphone: PermissionStatus = PermissionStatus.Granted,
    notifications: PermissionStatus = PermissionStatus.Granted,
    location: PermissionStatus = PermissionStatus.Denied,
    preciseLocation: PermissionStatus = location,
) = PermissionState(camera, microphone, notifications, location, preciseLocation)

class FakeLocationSource : LocationSource {
    var isOn = true
    val updates = MutableSharedFlow<LocationUpdate>()
    override fun isTurnedOn() = isOn
    override fun updates(tripId: Long, isPrecise: Boolean, intervalMs: StateFlow<Long>): Flow<LocationUpdate> = updates
    override val intervalMs = null
}

/** Keeps the logs in memory. */
class FakeTripLogStore : TripLogStore {
    val logs = mutableMapOf<Long, TripTrack>()
    override val trips = MutableStateFlow<Set<Long>?>(null)
    var readError: Exception? = null
    var deleteSucceeds = true

    override suspend fun load() {
        trips.value = logs.keys.toSet()
    }

    override suspend fun append(tripId: Long, track: TripTrack, isContinued: Boolean) {
        logs[tripId] = track
        load()
    }

    override suspend fun read(tripId: Long): TripTrack? {
        readError?.let { throw it }
        return logs[tripId]
    }

    override suspend fun delete(tripId: Long): Boolean {
        if (deleteSucceeds) logs -= tripId
        load()
        return deleteSucceeds
    }
}

class FakeTripLogSharing : TripLogSharing {
    var error: Exception? = null
    val shared = mutableListOf<TripTrack>()

    override suspend fun share(track: TripTrack) {
        error?.let { throw it }
        shared += track
    }

    override suspend fun clear() = Unit
}

fun tripLogger(
    session: RecordingSession,
    settings: SettingsRepository,
    permissions: PermissionGateway,
    scope: CoroutineScope,
    source: LocationSource = FakeLocationSource(),
) = TripLogger(session.state, settings.settings, permissions, source, FakeTripLogStore(), MutableStateFlow(CoolLevel.Normal), scope) { throw it }

fun tripLogs(
    repository: RecordingRepository,
    session: StateFlow<SessionState>,
    scope: CoroutineScope,
    store: TripLogStore = FakeTripLogStore(),
    sharing: TripLogSharing = FakeTripLogSharing(),
) = TripLogs(store, sharing, repository, session, scope) { throw it }

class FakePhoneLogStore : PhoneLogStore {
    val logs = mutableMapOf<Long, String>()
    override val trips = MutableStateFlow<Set<Long>?>(null)

    override suspend fun load() {
        trips.value = logs.keys.toSet()
    }

    override suspend fun append(tripId: Long, head: String, rows: String) = error("not expected")
    override suspend fun read(tripId: Long) = logs[tripId]

    override suspend fun delete(tripId: Long): Boolean {
        logs -= tripId
        load()
        return true
    }
}

class FakePhoneLogSharing : PhoneLogSharing {
    val shared = mutableListOf<String>()

    override suspend fun share(tripId: Long, csv: String) {
        shared += csv
    }

    override suspend fun clear() = Unit
}

fun phoneLogs(
    repository: RecordingRepository,
    session: StateFlow<SessionState>,
    scope: CoroutineScope,
    store: PhoneLogStore = FakePhoneLogStore(),
    sharing: PhoneLogSharing = FakePhoneLogSharing(),
) = PhoneLogs(store, sharing, repository, session, scope) { throw it }

class FakeImpactLogStore : ImpactLogStore {
    val logs = mutableMapOf<Long, String>()
    override val trips = MutableStateFlow<Set<Long>?>(null)

    /** Null if storage does not answer. */
    var size: Long? = 0

    override suspend fun load() {
        trips.value = logs.keys.toSet()
    }

    override suspend fun append(tripId: Long, head: String, lines: String) = error("not expected")
    override suspend fun read(tripId: Long) = logs[tripId]
    override suspend fun sizeBytes(): Long = size ?: throw IllegalStateException("no storage")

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

class FakeImpactLogSharing : ImpactLogSharing {
    val shared = mutableListOf<String>()

    override suspend fun share(tripId: Long, log: String) {
        shared += log
    }

    override suspend fun clear() = Unit
}

private class FakeAccelerationSource(override val sensor: AccelerationSensor?) : AccelerationSource {
    override fun values(): Flow<Acceleration> = error("not expected")
    override fun timeMs(tripId: Long, timeNs: Long) = error("not expected")
}

fun impactLogs(
    repository: RecordingRepository,
    session: StateFlow<SessionState>,
    scope: CoroutineScope,
    store: ImpactLogStore = FakeImpactLogStore(),
    totals: ImpactTotalsStore = FakeImpactTotals(),
    sensor: AccelerationSensor? = null,
    sharing: ImpactLogSharing = FakeImpactLogSharing(),
) = ImpactLogs(store, totals, sharing, FakeAccelerationSource(sensor), repository, session, scope) { throw it }

class FakeMomentStore : MomentStore {
    override val trips = MutableStateFlow<Set<Long>?>(null)
    val files = mutableMapOf<Long, String>()

    override suspend fun load() {
        trips.value = files.keys.toSet()
    }

    override suspend fun append(tripId: Long, lines: String) {
        files[tripId] = files[tripId].orEmpty() + lines
    }

    override suspend fun read(tripId: Long) = files[tripId]

    override suspend fun delete(tripId: Long): Boolean {
        files -= tripId
        return true
    }
}

class FakeMomentNewsStore(var stored: OneFileNews = OneFileNews.NotNeeded) : MomentNewsStore {
    override suspend fun oneFileNews() = stored

    override suspend fun setOneFileNews(news: OneFileNews) {
        stored = news
    }
}

fun momentKeeper(
    session: RecordingSession,
    repository: RecordingRepository,
    cleanup: VideoCleanup,
    scope: CoroutineScope,
    moments: Moments = Moments(FakeMomentStore()) { throw it },
    newsStore: MomentNewsStore = FakeMomentNewsStore(),
): MomentKeeper {
    // As the first look at the videos does. Until then every video could be needed.
    scope.launch { moments.load() }
    return MomentKeeper(session.state, repository, cleanup, moments, newsStore, scope)
}

object FakeBackgroundCapture : BackgroundCapture {
    override suspend fun acquire(withAudio: Boolean) = true
    override fun release() = Unit
}

class FakeSettingsRepository : SettingsRepository {
    override val settings = MutableStateFlow(AppSettings())

    val savedZooms = mutableListOf<Zoom>()

    override suspend fun setVideoQuality(quality: VideoQuality) {
        settings.value = settings.value.copy(videoQuality = quality)
    }

    override suspend fun setCameraMode(mode: CameraMode) {
        settings.value = settings.value.copy(cameraMode = mode)
    }

    override suspend fun setDualLayout(layout: DualLayout) {
        settings.value = settings.value.copy(dualLayout = layout)
    }

    override suspend fun setClipLength(length: ClipLength) {
        settings.value = settings.value.copy(clipLength = length)
    }

    override suspend fun setCoolChoice(choice: CoolChoice) {
        settings.value = settings.value.copy(coolChoice = choice)
    }

    override suspend fun setDarkensScreen(darkensScreen: Boolean) {
        settings.value = settings.value.copy(darkensScreen = darkensScreen)
    }

    override suspend fun setPictureRate(rate: PictureRate) {
        settings.value = settings.value.copy(pictureRate = rate)
    }

    override suspend fun setDeleteAfter(period: RetentionPeriod?) {
        settings.value = settings.value.copy(deleteAfter = period)
    }

    override suspend fun setWhenFull(whenFull: WhenFull) {
        settings.value = settings.value.copy(whenFull = whenFull)
    }

    override suspend fun setRecordSound(recordSound: Boolean) {
        settings.value = settings.value.copy(recordSound = recordSound)
    }

    override suspend fun setLogTrips(logTrips: Boolean) {
        settings.value = settings.value.copy(logTrips = logTrips)
    }

    override suspend fun setLogPhone(logPhone: Boolean) {
        settings.value = settings.value.copy(logPhone = logPhone)
    }

    override suspend fun setTestsImpacts(testsImpacts: Boolean) {
        settings.value = settings.value.copy(testsImpacts = testsImpacts)
    }

    override suspend fun setZoom(zoom: Zoom) {
        savedZooms += zoom
        settings.value = settings.value.copy(zoom = zoom)
    }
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

val TestTime = Instant.parse("2026-12-23T12:00:00Z")

/** Its time stands still at [TestTime]. */
fun videoCleanup(
    repository: RecordingRepository,
    settings: SettingsRepository,
    scope: CoroutineScope,
    store: CleanupStore = FakeCleanupStore(),
) = VideoCleanup(
    repository,
    settings,
    store,
    scope,
    object : Clock {
        override fun now() = TestTime
    },
    { TimeZone.UTC },
)

class FakeCameraCapabilities : CameraCapabilities {
    var supported = VideoQuality.entries.toSet()
    var supportedByBoth = VideoQuality.entries.toSet()
    var supportsBoth = true
    override suspend fun supportedQualities(mode: CameraMode) =
        if (mode == CameraMode.FrontAndRear) supportedByBoth else supported
    override suspend fun supportsFrontAndRear() = supportsBoth
    var lowRate: LowPictureRate? = LowPictureRate(15)
    var lowRateOfWideLens: LowPictureRate? = LowPictureRate(15)
    var lowRateOfBoth: LowPictureRate? = LowPictureRate(15)
    override suspend fun lowPictureRate(mode: CameraMode, zoom: Zoom) = when {
        mode == CameraMode.FrontAndRear -> lowRateOfBoth
        zoom is Zoom.WideLens -> lowRateOfWideLens
        else -> lowRate
    }

    override fun retryLowPictureRate() {
        lowRate = lowRate?.copy(obstacle = null)
        lowRateOfWideLens = lowRateOfWideLens?.copy(obstacle = null)
        lowRateOfBoth = lowRateOfBoth?.copy(obstacle = null)
    }
}

fun recording(
    id: String,
    createdAtEpochMs: Long = 0,
    durationMs: Long? = 1_000,
    sizeBytes: Long = 1_000,
    tripId: Long = createdAtEpochMs,
    isKept: Boolean = false,
) = Recording(
    id = id,
    tripId = tripId,
    createdAtEpochMs = createdAtEpochMs,
    isDateKnown = true,
    durationMs = durationMs,
    sizeBytes = sizeBytes,
    isKept = isKept,
)
