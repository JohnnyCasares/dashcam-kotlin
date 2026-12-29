package dev.dashcam.poc

import android.content.Context
import android.os.Environment
import android.util.Log
import android.view.accessibility.AccessibilityManager
import dev.dashcam.poc.data.AndroidAccelerationSource
import dev.dashcam.poc.data.AndroidImpactLogSharing
import dev.dashcam.poc.data.AndroidLocationSource
import dev.dashcam.poc.data.AndroidPermissionGateway
import dev.dashcam.poc.data.AndroidPhoneLogSharing
import dev.dashcam.poc.data.AndroidPhoneMonitor
import dev.dashcam.poc.data.AndroidTripLogSharing
import dev.dashcam.poc.data.AndroidVideoInspector
import dev.dashcam.poc.data.CameraXVideoRecorder
import dev.dashcam.poc.data.DurationCache
import dev.dashcam.poc.data.FileImpactLogStore
import dev.dashcam.poc.data.FileMomentStore
import dev.dashcam.poc.data.FilePhoneLogStore
import dev.dashcam.poc.data.FileRecordingRepository
import dev.dashcam.poc.data.FileTripLogStore
import dev.dashcam.poc.data.LowRateResults
import dev.dashcam.poc.data.PreferencesCleanupStore
import dev.dashcam.poc.data.PreferencesImpactTotals
import dev.dashcam.poc.data.PreferencesMomentNewsStore
import dev.dashcam.poc.data.PreferencesSettingsRepository
import dev.dashcam.poc.data.RecordingFiles
import dev.dashcam.poc.data.RecorderOverrides
import dev.dashcam.poc.data.TripClock
import dev.dashcam.poc.data.installedVersion
import dev.dashcam.poc.domain.CoolSteps
import dev.dashcam.poc.domain.HeatWatch
import dev.dashcam.poc.domain.ImpactLogs
import dev.dashcam.poc.domain.ImpactTest
import dev.dashcam.poc.domain.MomentKeeper
import dev.dashcam.poc.domain.Moments
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.PhoneLogger
import dev.dashcam.poc.domain.PhoneLogs
import dev.dashcam.poc.domain.RecordingLimits
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.TripLogger
import dev.dashcam.poc.domain.TripLogs
import dev.dashcam.poc.domain.VideoCleanup
import dev.dashcam.poc.presentation.AppDependencies
import dev.dashcam.poc.recording.RecordingAlerts
import dev.dashcam.poc.recording.RecordingNotifications
import dev.dashcam.poc.recording.RecordingServiceLauncher
import dev.dashcam.poc.recording.ServiceBackgroundCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

/** The composition root: the only place where implementations are created and connected. */
class AppContainer(context: Context, limits: RecordingLimits, recorderOverrides: RecorderOverrides, cleanupClock: Clock) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val isAppVisible = MutableStateFlow(false)
    private val files = RecordingFiles { context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) }
    private val tripClock = TripClock()
    private val moments = Moments(FileMomentStore(File(context.noBackupFilesDir, "moments")), ::logMomentProblem)
    private val repository = FileRecordingRepository(
        files,
        AndroidVideoInspector(),
        DurationCache(File(context.cacheDir, "durations")),
        moments,
        tripClock,
    )
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val recorder = CameraXVideoRecorder(
        context,
        files,
        scope,
        LowRateResults(preferences, installedVersion(context)),
        recorderOverrides,
    )
    private val settings = PreferencesSettingsRepository(preferences)
    val extension = appExtension(context)
    private val cleanup = VideoCleanup(
        repository,
        settings,
        PreferencesCleanupStore(preferences),
        scope,
        cleanupClock,
        neededVideos = extension?.neededVideos ?: MutableStateFlow(emptySet()),
    )

    val notifications = RecordingNotifications(context)
    val backgroundCapture = ServiceBackgroundCapture(RecordingServiceLauncher(context))
    private val session = RecordingSession(
        recorder,
        repository,
        backgroundCapture,
        cleanup,
        settings.settings,
        scope,
        limits,
        heatPatience = 300.milliseconds,
    )

    val momentKeeper =
        MomentKeeper(session.state, repository, cleanup, moments, PreferencesMomentNewsStore(preferences), scope)
    private val alerts = RecordingAlerts(session.state, notifications, scope)
    val permissions = AndroidPermissionGateway(context)
    private val phoneMonitor = AndroidPhoneMonitor(context, tripClock, repository::freeBytes)
    val heatWatch = HeatWatch(session.state, phoneMonitor, scope, ::logHeatProblem)
    private val coolSteps = CoolSteps(session, settings.settings, heatWatch.state, recorder, scope, ::logHeatProblem)
    private val tripLogStore = FileTripLogStore(File(context.noBackupFilesDir, "trip-logs"))
    private val locationSource = AndroidLocationSource(context, tripClock)
    private val tripLogger = TripLogger(
        session.state,
        settings.settings,
        permissions,
        locationSource,
        tripLogStore,
        coolSteps.level,
        scope,
        ::logTripLogProblem,
    )
    private val tripLogs =
        TripLogs(tripLogStore, AndroidTripLogSharing(context), repository, session.state, scope, ::logTripLogProblem)
    private val phoneLogStore = FilePhoneLogStore(File(context.noBackupFilesDir, "phone-logs"))
    private val phoneLogs =
        PhoneLogs(phoneLogStore, AndroidPhoneLogSharing(context), repository, session.state, scope, ::logPhoneLogProblem)
    private val accelerationSource = AndroidAccelerationSource(context, tripClock)
    private val impactLogStore = FileImpactLogStore(File(context.noBackupFilesDir, "impact-tests"))
    private val impactTotals = PreferencesImpactTotals(preferences)
    private val impactLogs = ImpactLogs(
        impactLogStore,
        impactTotals,
        AndroidImpactLogSharing(context),
        accelerationSource,
        repository,
        session.state,
        scope,
        ::logImpactTestProblem,
    )
    val dependencies = AppDependencies(
        session,
        repository,
        cleanup,
        settings,
        recorder,
        permissions,
        limits,
        tripLogger,
        tripLogs,
        phoneLogs,
        impactLogs,
        momentKeeper,
        moments.byTrip,
        heatWatch.state,
        coolSteps.level,
        isExploredByTouch = context.getSystemService(AccessibilityManager::class.java)::isTouchExplorationEnabled,
        extension,
    )
    val platformViews = AndroidPlatformViews(recorder.previewStream, recorder.displayRotation, files)

    init {
        PhoneLogger(
            session.state,
            settings.settings,
            isAppVisible,
            phoneMonitor,
            recorder,
            locationSource::intervalMs,
            heatWatch.state,
            phoneLogStore,
            scope,
            ::logPhoneLogProblem,
        )
        ImpactTest(
            session.state,
            settings.settings,
            accelerationSource,
            impactLogStore,
            impactTotals,
            phoneMonitor,
            repository::freeBytes,
            limits.minFreeToContinue,
            scope,
            Dispatchers.Default,
            ::logImpactTestProblem,
        )
        extension?.start(
            repository,
            session.state,
            settings.settings,
            tripLogs.finished,
            phoneLogs.finished,
            impactLogs.finished,
        )
        scope.launch { logSession() }
        scope.launch { logCooling() }
        scope.launch { tripLogger.state.collect { Log.i(TAG, "tripLog=$it") } }
        scope.launch { momentKeeper.state.collect { Log.i(TAG, "moment=$it") } }
        scope.launch { loadRecordings() }
    }

    /** Resumed, and not only visible. */
    fun setInFront(isInFront: Boolean) = recorder.setInFront(isInFront)

    fun setAppVisible(visible: Boolean) {
        isAppVisible.value = visible
        recorder.setAppVisible(visible)
        alerts.setAppVisible(visible)
    }

    private suspend fun loadRecordings() {
        try {
            val recovered = repository.recoverInterrupted()
            if (recovered > 0) Log.i(TAG, "Recovered $recovered interrupted recording(s)")
            repository.refresh()
        } catch (e: IOException) {
            // Shown to the user when they open the gallery, which refreshes again.
            Log.w(TAG, "Cannot read the recordings", e)
        }
    }

    /** Neither this nor anything else in the system's log says where the phone is. */
    private fun logTripLogProblem(problem: Throwable) {
        Log.w(TAG, "The trip log has a problem: ${problem::class.simpleName}")
    }

    private fun logPhoneLogProblem(problem: Throwable) {
        Log.w(TAG, "The battery log has a problem: ${problem::class.simpleName}")
    }

    private fun logImpactTestProblem(problem: Throwable) {
        Log.w(TAG, "The impact test has a problem: ${problem::class.simpleName}")
    }

    private fun logMomentProblem(problem: Throwable) {
        Log.w(TAG, "A saved moment has a problem: ${problem::class.simpleName}")
    }

    private fun logHeatProblem(problem: Throwable) {
        Log.w(TAG, "The heat of the phone cannot be read: ${problem::class.simpleName}")
    }

    private suspend fun logCooling() {
        combine(coolSteps.level, session.state) { level, state -> "coolLevel=$level coolRate=${state.coolRate}" }
            .distinctUntilChanged()
            .collect { Log.i(TAG, it) }
    }

    private suspend fun logSession() {
        var last: SessionState? = null
        session.state.collect { state ->
            if (last?.isWorthLogging(state) != false) {
                Log.i(TAG, "phase=${state.phase} notice=${state.notice}")
                last = state
            }
        }
    }

    /** Everything except elapsed time that moved by less than [ELAPSED_LOG_INTERVAL_MS]. */
    private fun SessionState.isWorthLogging(next: SessionState): Boolean {
        val before = phase
        val after = next.phase
        return notice != next.notice ||
            before !is Phase.Recording ||
            after !is Phase.Recording ||
            after.elapsedMs - before.elapsedMs >= ELAPSED_LOG_INTERVAL_MS
    }

    private companion object {
        const val TAG = "DashCam"
        const val ELAPSED_LOG_INTERVAL_MS = 5_000
    }
}
