package dev.dashcam.poc.presentation.record

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.CoolRate
import dev.dashcam.poc.domain.CoolState
import dev.dashcam.poc.domain.MomentCause
import dev.dashcam.poc.domain.MomentKeeper
import dev.dashcam.poc.domain.MomentState
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.OneFileNews
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.Restart
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.SettingsRepository
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.domain.TripLogState
import dev.dashcam.poc.domain.TripLogger
import dev.dashcam.poc.domain.Zoom
import dev.dashcam.poc.domain.ZoomState
import dev.dashcam.poc.domain.isBusy
import dev.dashcam.poc.domain.usesSameLensAs
import dev.dashcam.poc.presentation.SoundSwitch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

sealed interface RecordUiState {
    data class NeedsPermission(val permanent: Boolean) : RecordUiState
    data class Camera(
        val phase: Phase,
        /** Null unless the trip is about to go on with another recording. */
        val restart: Restart?,
        /** How much of the trip is recorded. */
        val tripMs: Long,
        val isFrontCameraOff: Boolean,
        /** "Record" was pressed before the camera was ready. */
        val isWaitingForCamera: Boolean,
        val canStop: Boolean,
        val notice: Notice?,
        /** What the user has chosen, which can differ from [sound] while recording. */
        val wantsSound: Boolean,
        val isMicrophoneAllowed: Boolean,
        /** Null while there is nothing to say about it yet. */
        val sound: Sound?,
        val zoom: ZoomState?,
        val hint: RecordHint?,
        /** Both cameras are in use, so using one may solve a problem. */
        val canUseRearOnly: Boolean,
        val tripLog: TripLogState,
        val heat: CoolLevel,
        /** What is done about the heat. */
        val coolRate: CoolRate?,
    ) : RecordUiState
}

data class MomentUiState(
    /** What became of the moment that was saved last. */
    val result: MomentState? = null,
    /** It keeps all of the recording, and the user can still decide against that. */
    val asksAboutOneFile: Boolean = false,
    /** All of a recording was kept already, and the user has not been told why. */
    val tellsAboutOneFile: Boolean = false,
)

/** Why something the user tried has no effect yet. */
enum class RecordHint { LensLocked, SoundFromNext }

class RecordViewModel(
    private val session: RecordingSession,
    private val permissions: PermissionGateway,
    private val settings: SettingsRepository,
    private val tripLogger: TripLogger,
    private val momentKeeper: MomentKeeper,
    cool: StateFlow<CoolState?>,
    coolStep: StateFlow<CoolLevel>,
    isExploredByTouch: () -> Boolean,
) : ViewModel() {

    private val permissionState = MutableStateFlow(permissions.current())
    private val soundSwitch = SoundSwitch(settings, permissions)
    private val hint = MutableStateFlow<RecordHint?>(null)
    private var hintTimer: Job? = null
    private var isAppVisible = false
    private var isInView = false
    private var isInUse = false
    private var leaving: Job? = null
    private var hasPinched = false

    /** Runs for a moment after "Record", in which another press belongs to a double tap. */
    private var doubleTap: Job? = null

    private val darkScreen =
        DarkScreen(session.state, settings.settings, coolStep, viewModelScope, isExploredByTouch)
    val isDark: StateFlow<Boolean> = darkScreen.isOn
    val darkScreenTakesBack: StateFlow<Boolean> = darkScreen.takesBack

    private val asksAboutOneFile = MutableStateFlow(false)
    val moment: StateFlow<MomentUiState> =
        combine(
            momentKeeper.state,
            // A tap in the notification takes the question away.
            combine(asksAboutOneFile, momentKeeper.canTakeBackOneFile, Boolean::and),
            momentKeeper.oneFileNews,
        ) { result, asks, news ->
            MomentUiState(result, asks, tellsAboutOneFile = news == OneFileNews.Due && !asks)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, MomentUiState())

    val uiState: StateFlow<RecordUiState> =
        combine(
            combine(session.state, cool, ::Pair),
            permissionState,
            hint,
            settings.settings,
            tripLogger.state,
            ::toUiState,
        ).stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            toUiState(
                session.state.value to cool.value,
                permissionState.value,
                hint.value,
                settings.settings.value,
                tripLogger.state.value,
            ),
        )

    init {
        viewModelScope.launch {
            session.state.map { it.notice }.distinctUntilChanged().collectLatest { notice ->
                if (notice == Notice.Saved(StopReason.User)) {
                    delay(MESSAGE_DURATION)
                    session.dismissNotice()
                }
            }
        }
        viewModelScope.launch {
            session.state.map { it.canStop }.distinctUntilChanged().collect { canStop ->
                if (!canStop) closeOneFileQuestion()
            }
        }
    }

    fun onAppVisibleChanged(isVisible: Boolean) {
        isAppVisible = isVisible
        updateDarkScreen()
        updateCameraWanted()
    }

    /** The camera stays on for a moment, so that sliding to and fro does not switch it again and again. */
    fun onInViewChanged(isInView: Boolean) {
        this.isInView = isInView
        updateDarkScreen()
        leaving?.cancel()
        if (isInView) {
            setInUse(true)
        } else {
            leaving = viewModelScope.launch {
                delay(CAMERA_LINGER)
                setInUse(false)
            }
        }
    }

    private fun updateDarkScreen() = darkScreen.setInFront(isAppVisible && isInView)

    /** Only while recording. */
    fun goDark() = darkScreen.turnOn()

    fun lightUp() = darkScreen.turnOff()

    fun onTouch(isDown: Boolean) = darkScreen.onTouch(isDown)

    private fun setInUse(isInUse: Boolean) {
        this.isInUse = isInUse
        updateCameraWanted()
    }

    /** The user can change permissions in the system settings and come back. */
    fun refreshPermissions() {
        onPermissions(permissions.current())
        tripLogger.refreshAccess()
        viewModelScope.launch { soundSwitch.onReturn() }
    }

    /** What every recording needs at once, so that nothing has to be asked while driving. */
    fun requestPermissions() {
        val needed = setOf(AppPermission.Camera, AppPermission.Notifications)
        request(if (settings.settings.value.recordSound) needed + AppPermission.Microphone else needed)
    }

    fun openSettings() = permissions.openAppSettings()

    /** Takes effect at once, unless a recording has been started without sound. */
    fun setSound(isOn: Boolean) {
        viewModelScope.launch {
            soundSwitch.set(isOn)
            onPermissions(permissions.current())
            val sound = (session.state.value.phase as? Phase.Recording)?.sound
            if (isOn && settings.settings.value.recordSound && sound == Sound.Off) {
                show(RecordHint.SoundFromNext)
            } else if (hint.value == RecordHint.SoundFromNext) {
                dismissHint()
            }
        }
    }

    fun onRecordButton() {
        val isDoubleTap = doubleTap?.isActive == true
        if (!session.state.value.canStop) {
            session.start(canRecordSound = permissionState.value.microphone == PermissionStatus.Granted)
            if (!isDoubleTap) doubleTap = viewModelScope.launch { delay(DOUBLE_TAP) }
        } else if (!isDoubleTap) {
            session.stop()
        }
    }

    /**
     * Saves it at once. If only that keeps all of the recording and the user does not know about it yet, asks
     * afterwards.
     */
    fun saveMoment() {
        momentKeeper.save(MomentCause.Button)
        asksAboutOneFile.value = momentKeeper.canTakeBackOneFile.value && momentKeeper.oneFileNews.value != OneFileNews.Known
    }

    fun keepOneFile() {
        asksAboutOneFile.value = false
        momentKeeper.confirmOneFileNews()
    }

    fun takeBackOneFile() {
        asksAboutOneFile.value = false
        momentKeeper.takeBackOneFile()
    }

    /** Without an answer it stays saved, and the page goes on saying so. */
    fun closeOneFileQuestion() {
        asksAboutOneFile.value = false
    }

    fun dismissOneFileNews() = momentKeeper.confirmOneFileNews()

    fun selectZoom(zoom: Zoom) {
        val state = session.state.value
        val current = state.zoom?.current ?: return
        if (state.phase.isBusy && !zoom.usesSameLensAs(current)) {
            show(RecordHint.LensLocked)
            return
        }
        session.setZoom(zoom)
        saveZoom(zoom)
    }

    /** Ignored on the wide lens, which has no zoom. */
    fun onPinch(factor: Float) {
        val current = session.state.value.zoom?.current as? Zoom.Ratio ?: return
        session.setZoom(Zoom.Ratio(current.value * factor))
        hasPinched = true
    }

    /** Saved only now, because a pinch passes through many values. */
    fun onPinchEnd() {
        if (!hasPinched) return
        hasPinched = false
        session.state.value.zoom?.let { saveZoom(it.current) }
    }

    fun dismissHint() {
        hintTimer?.cancel()
        hint.value = null
    }

    fun retryCamera() = session.retry()

    fun useRearOnly() {
        viewModelScope.launch {
            settings.setCameraMode(CameraMode.RearOnly)
            session.retry()
        }
    }

    fun dismissNotice() = session.dismissNotice()

    private fun saveZoom(zoom: Zoom) {
        viewModelScope.launch { settings.setZoom(zoom) }
    }

    private fun show(newHint: RecordHint) {
        hint.value = newHint
        hintTimer?.cancel()
        hintTimer = viewModelScope.launch {
            delay(MESSAGE_DURATION)
            hint.value = null
        }
    }

    private fun request(wanted: Set<AppPermission>) {
        viewModelScope.launch { onPermissions(permissions.request(wanted)) }
    }

    private fun onPermissions(state: PermissionState) {
        permissionState.value = state
        updateCameraWanted()
    }

    private fun updateCameraWanted() {
        session.setCameraWanted(isAppVisible && isInUse && permissionState.value.camera == PermissionStatus.Granted)
    }

    private fun toUiState(
        sessionAndHeat: Pair<SessionState, CoolState?>,
        permissions: PermissionState,
        hint: RecordHint?,
        settings: AppSettings,
        tripLog: TripLogState,
    ): RecordUiState {
        val (session, cool) = sessionAndHeat
        return if (permissions.camera == PermissionStatus.Granted) {
            RecordUiState.Camera(
                phase = session.phase,
                restart = session.restart,
                tripMs = session.tripMs,
                isFrontCameraOff = session.isFrontCameraOff,
                isWaitingForCamera = session.isWaitingForCamera,
                canStop = session.canStop,
                notice = session.notice,
                wantsSound = settings.recordSound,
                isMicrophoneAllowed = permissions.microphone == PermissionStatus.Granted,
                sound = soundToShow(session.phase, settings.recordSound, permissions.microphone),
                zoom = session.zoom,
                hint = hint,
                canUseRearOnly = settings.cameraMode == CameraMode.FrontAndRear,
                tripLog = tripLog,
                heat = cool?.level ?: CoolLevel.Normal,
                coolRate = session.coolRate,
            )
        } else {
            RecordUiState.NeedsPermission(
                permanent = permissions.camera == PermissionStatus.PermanentlyDenied,
            )
        }
    }

    /** Before a recording runs, what it will be. */
    private fun soundToShow(phase: Phase, isWanted: Boolean, microphone: PermissionStatus): Sound? = when {
        phase is Phase.Recording -> phase.sound
        phase != Phase.Ready && phase != Phase.Starting -> null
        !isWanted -> Sound.Off
        microphone != PermissionStatus.Granted -> Sound.Unavailable
        else -> Sound.On
    }

    private companion object {
        val MESSAGE_DURATION = 4.seconds
        val CAMERA_LINGER = 1.seconds
        val DOUBLE_TAP = 1.seconds
    }
}
