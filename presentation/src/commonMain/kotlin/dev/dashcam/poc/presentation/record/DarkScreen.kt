package dev.dashcam.poc.presentation.record

import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.Restart
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.Sound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Decides when the record page goes dark: only while it records, when the user says so or some time after the last
 * touch, if that is turned on in Settings. What the user should know lights it up again, but not that the front camera is
 * left out: that is because of the heat, and light makes more of it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DarkScreen(
    private val session: StateFlow<SessionState>,
    settings: StateFlow<AppSettings>,
    coolLevel: StateFlow<CoolLevel>,
    scope: CoroutineScope,
    /** Then the user finds the buttons by touching, and the screen never goes dark by itself. */
    private val isExploredByTouch: () -> Boolean,
) {
    /** What is worth looking at when it changes. */
    private data class News(val isRecording: Boolean, val notice: Notice?, val sound: Sound?, val hasPermit: Boolean?)

    /** [count] tells two short touches apart. */
    private data class Touch(val isDown: Boolean, val count: Int)

    private data class Countdown(val duration: Duration?, val touch: Touch)

    private val _isOn = MutableStateFlow(false)
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    /**
     * Going back only lights the page up, also a moment later: the finger that makes this gesture has already lit it up
     * when the gesture ends.
     */
    val takesBack: StateFlow<Boolean> = isOn
        .transformLatest { isOn ->
            if (!isOn) delay(BACK_GUARD)
            emit(isOn)
        }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private val isInFront = MutableStateFlow(false)
    private val touch = MutableStateFlow(Touch(isDown = false, count = 0))

    init {
        scope.launch {
            session.filter { it.restart != Restart.VeryHot }
                .map(::newsOf)
                .distinctUntilChanged()
                .collect { turnOff() }
        }
        val patience = combine(settings, coolLevel, ::patienceFor)
        val isRecording = session.map { it.phase is Phase.Recording }
        scope.launch {
            combine(patience, isRecording, isInFront, isOn, touch) { patience, isRecording, isInFront, isOn, touch ->
                Countdown(patience.takeIf { isRecording && isInFront && !isOn && !touch.isDown }, touch)
            }
                .distinctUntilChanged()
                .collectLatest { countdown ->
                    delay(countdown.duration ?: return@collectLatest)
                    if (!isExploredByTouch()) turnOn()
                }
        }
    }

    /** The record page can be seen. */
    fun setInFront(isInFront: Boolean) {
        this.isInFront.value = isInFront
        if (!isInFront) turnOff()
    }

    fun onTouch(isDown: Boolean) {
        val last = touch.value
        if (isDown != last.isDown) touch.value = Touch(isDown, last.count + 1)
    }

    fun turnOn() {
        if (session.value.phase is Phase.Recording && isInFront.value) _isOn.value = true
    }

    fun turnOff() {
        _isOn.value = false
    }

    private fun newsOf(state: SessionState): News {
        val recording = state.phase as? Phase.Recording
        val notice = state.notice.takeUnless { it is Notice.FrontCameraOff || it is Notice.BothCamerasAgain }
        return News(recording != null, notice, recording?.sound, recording?.continuesInBackground)
    }

    /** Null: never. */
    private fun patienceFor(settings: AppSettings, coolLevel: CoolLevel): Duration? = when {
        !settings.darkensScreen -> null
        coolLevel >= CoolLevel.Warm -> PATIENCE_WHEN_WARM
        else -> PATIENCE
    }

    private companion object {
        val PATIENCE = 1.minutes
        val PATIENCE_WHEN_WARM = 10.seconds
        val BACK_GUARD = 2.seconds
    }
}
