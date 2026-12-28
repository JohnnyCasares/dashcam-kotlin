package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/**
 * Does something about a hot phone, if the user lets it. No step may end or disturb a recording, except the change from
 * both cameras to the rear one: that leaves a gap of a few seconds, see docs/PLAN-V12.md. An error here changes nothing.
 */
class CoolSteps(
    private val session: RecordingSession,
    settings: StateFlow<AppSettings>,
    cool: StateFlow<CoolState?>,
    private val camera: CameraCapabilities,
    scope: CoroutineScope,
    private val onProblem: (Throwable) -> Unit,
) {
    /** What the camera has to be asked about, and when to ask again: after each phase it can have failed. */
    private data class RateQuestion(
        val isHot: Boolean,
        val isHeatKnown: Boolean,
        val mode: CameraMode,
        val zoom: Zoom,
        val phase: Any,
    )

    /** What the steps go by: [CoolLevel.Normal] if they are turned off, or if nothing is known. */
    val level: StateFlow<CoolLevel> = combine(settings, cool, ::levelFor)
        .stateIn(scope, SharingStarted.Eagerly, levelFor(settings.value, cool.value))

    init {
        scope.launch {
            combine(cool, settings, session.state.map { askingPhase(it.phase) }.distinctUntilChanged()) { cool, settings, phase ->
                RateQuestion(
                    isHot = levelFor(settings, cool) >= CoolLevel.Hot && settings.pictureRate == PictureRate.Normal,
                    isHeatKnown = cool != null,
                    settings.cameraMode,
                    settings.zoom,
                    phase,
                )
            }
                .distinctUntilChanged()
                .collectLatest {
                    if (it.isHot) session.expectAutomaticRate()
                    session.setAutomaticRate(if (it.isHot) rateFor(it.mode, it.zoom) else null, it.isHeatKnown)
                }
        }
        scope.launch { leaveFrontCameraOut(cool) }
    }

    /**
     * A phone that is hot for a moment should not cost a gap, so it has to be very hot all the time, and not only until
     * the level falls. The time is that of the recording, because timers are late
     * while the screen is off.
     */
    private suspend fun leaveFrontCameraOut(cool: StateFlow<CoolState?>) {
        var veryHotSinceMs: Long? = null
        combine(level, cool, session.state) { level, cool, state ->
            (state.phase as? Phase.Recording)?.elapsedMs.takeIf { level == CoolLevel.VeryHot && cool?.isReached == true }
        }.collect { elapsedMs ->
            // Another recording counts from its own beginning.
            val sinceMs = veryHotSinceMs?.takeIf { elapsedMs != null && it <= elapsedMs } ?: elapsedMs
            veryHotSinceMs = sinceMs
            if (elapsedMs == null || sinceMs == null || elapsedMs - sinceMs < VERY_HOT_PATIENCE_MS) return@collect
            if (session.canGoOnWithRearOnly) session.goOnWithRearOnly(rateOfRearOnly())
        }
    }

    /** That of the main lens, whatever is chosen for recordings with one camera. */
    private suspend fun rateOfRearOnly(): Int? = withTimeoutOrNull(RATE_PATIENCE) {
        rateFor(CameraMode.RearOnly, Zoom.Ratio(1f))
    }

    /** Pressing "Record" while the camera opens is no reason to ask again, which would only take longer. */
    private fun askingPhase(phase: Phase): Any = if (phase == Phase.Starting) Phase.Opening::class else phase::class

    private fun levelFor(settings: AppSettings, cool: CoolState?): CoolLevel =
        cool?.level?.takeIf { settings.coolChoice == CoolChoice.Automatic } ?: CoolLevel.Normal

    /** Null if the camera has no such rate, or if it did not work with it. */
    private suspend fun rateFor(mode: CameraMode, zoom: Zoom): Int? = try {
        camera.lowPictureRate(mode, zoom)
            ?.takeIf { it.obstacle != RateObstacle.DoesNotWork }
            ?.perSecond
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        onProblem(e)
        null
    }

    private companion object {
        const val VERY_HOT_PATIENCE_MS = 120_000L
        val RATE_PATIENCE = 1.seconds
    }
}
