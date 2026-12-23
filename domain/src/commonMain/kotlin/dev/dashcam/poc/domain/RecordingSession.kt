package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

data class RecordingLimits(
    val minFreeToStart: Long = 500_000_000,
    val minFreeToContinue: Long = 200_000_000,
)

/**
 * The recording state machine. It outlives any screen, so a recording is always finalised and
 * saved even when the user leaves.
 *
 * Every function must be called on the single main thread that [scope] also runs on.
 */
class RecordingSession(
    private val recorder: VideoRecorder,
    private val repository: RecordingRepository,
    private val scope: CoroutineScope,
    private val limits: RecordingLimits = RecordingLimits(),
) {
    /** One press of the record button. [draft] is set at the moment the recorder is started. */
    private class Attempt {
        var draft: RecordingDraft? = null
        var nextStorageCheckMs = STORAGE_CHECK_INTERVAL_MS

        /** Set when the camera cannot be used again without reopening it. */
        var cameraProblem: CameraProblem? = null
    }

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private var cameraWanted = false
    private var attempt: Attempt? = null
    private var timeout: Job? = null

    private var phase: Phase
        get() = _state.value.phase
        set(value) {
            _state.value = _state.value.copy(phase = value)
        }

    init {
        scope.launch { recorder.events.collect(::onRecorderEvent) }
    }

    /** [wanted] means the camera screen is visible and the camera permission is granted. */
    fun setCameraWanted(wanted: Boolean) {
        cameraWanted = wanted
        when (phase) {
            Phase.CameraOff -> if (wanted) openCamera()
            Phase.Opening, Phase.Ready, is Phase.Failed -> if (!wanted) closeCamera(Phase.CameraOff)
            Phase.Starting, is Phase.Recording -> if (!wanted) requestStop(StopReason.Background)
            is Phase.Stopping -> Unit
        }
    }

    fun start(withAudio: Boolean) {
        if (phase != Phase.Ready) return
        val newAttempt = Attempt()
        attempt = newAttempt
        _state.value = SessionState(Phase.Starting, notice = null)
        startTimeout(START_TIMEOUT) {
            if (newAttempt.draft == null) {
                cancelPreparation(notice = Notice.StorageUnavailable)
            } else {
                requestStop(StopReason.Error)
            }
        }
        scope.launch { prepare(newAttempt, withAudio) }
    }

    fun stop() {
        if (phase == Phase.Starting || phase is Phase.Recording) requestStop(StopReason.User)
    }

    fun retry() {
        if (phase is Phase.Failed) openCamera()
    }

    fun dismissNotice() {
        _state.value = _state.value.copy(notice = null)
    }

    private fun openCamera() {
        phase = Phase.Opening
        startTimeout(OPEN_TIMEOUT) { closeCamera(Phase.Failed(CameraProblem.Timeout)) }
        recorder.openCamera()
    }

    private fun closeCamera(next: Phase) {
        timeout?.cancel()
        recorder.closeCamera()
        phase = next
    }

    /** Stopping or leaving meanwhile replaces [attempt], which is checked after each suspension. */
    private suspend fun prepare(current: Attempt, withAudio: Boolean) {
        try {
            val freeBytes = repository.freeBytes()
            if (attempt !== current) return
            if (freeBytes < limits.minFreeToStart) {
                cancelPreparation(notice = Notice.StorageLowCannotStart)
                return
            }
            val draft = repository.createDraft()
            if (attempt !== current) {
                repository.discard(draft)
                return
            }
            current.draft = draft
            recorder.start(draft, withAudio)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (attempt === current) cancelPreparation(notice = Notice.StorageUnavailable)
        }
    }

    private fun cancelPreparation(notice: Notice?) {
        timeout?.cancel()
        attempt = null
        _state.value = _state.value.copy(notice = notice)
        settle(cameraProblem = null)
    }

    private fun requestStop(reason: StopReason) {
        if (attempt?.draft == null) {
            cancelPreparation(notice = null)
            return
        }
        enterStopping(reason)
        recorder.stop()
    }

    private fun enterStopping(reason: StopReason) {
        val elapsedMs = (phase as? Phase.Recording)?.elapsedMs ?: 0
        phase = Phase.Stopping(reason, elapsedMs)
        if (reason == StopReason.CameraLost) attempt?.cameraProblem = CameraProblem.Unknown
        startTimeout(STOP_TIMEOUT) {
            attempt?.cameraProblem = CameraProblem.Timeout
            recorder.closeCamera()
            delay(STOP_TIMEOUT)
            save(reason)
        }
    }

    /** Always commits, whatever happened: the repository judges the file, not the event. */
    private fun save(reason: StopReason) {
        timeout?.cancel()
        val finished = attempt ?: return
        val draft = finished.draft ?: return
        // Late events for this draft are ignored from here on.
        finished.draft = null
        scope.launch {
            val saved = try {
                repository.commit(draft) != null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            attempt = null
            _state.value = _state.value.copy(
                notice = if (saved) Notice.Saved(reason) else Notice.NotSaved(reason),
            )
            settle(finished.cameraProblem)
        }
    }

    private fun settle(cameraProblem: CameraProblem?) {
        when {
            !cameraWanted -> closeCamera(Phase.CameraOff)
            cameraProblem != null -> closeCamera(Phase.Failed(cameraProblem))
            else -> phase = Phase.Ready
        }
    }

    private fun onRecorderEvent(event: RecorderEvent) {
        when (event) {
            RecorderEvent.CameraReady -> onCameraReady()
            is RecorderEvent.CameraFailed -> onCameraFailed(event.problem)
            is RecorderEvent.Started -> if (isCurrent(event.draftId)) onStarted(event.hasAudio)
            is RecorderEvent.Progress -> if (isCurrent(event.draftId)) onProgress(event.durationMs)
            is RecorderEvent.Finished -> if (isCurrent(event.draftId)) onFinished(event.cause)
        }
    }

    private fun isCurrent(draftId: String) = attempt?.draft?.id == draftId

    private fun onCameraReady() {
        if (phase != Phase.Opening) return
        timeout?.cancel()
        phase = Phase.Ready
    }

    private fun onCameraFailed(problem: CameraProblem) {
        when (phase) {
            Phase.Opening, Phase.Ready -> closeCamera(Phase.Failed(problem))
            Phase.Starting, is Phase.Recording ->
                if (attempt?.draft == null) {
                    timeout?.cancel()
                    attempt = null
                    closeCamera(Phase.Failed(problem))
                } else {
                    requestStop(StopReason.CameraLost)
                }
            is Phase.Stopping -> attempt?.cameraProblem = CameraProblem.Unknown
            Phase.CameraOff, is Phase.Failed -> Unit
        }
    }

    private fun onStarted(hasAudio: Boolean) {
        if (phase != Phase.Starting) return
        phase = Phase.Recording(elapsedMs = 0, hasAudio = hasAudio)
        restartStallTimeout()
    }

    private fun onProgress(durationMs: Long) {
        val recording = phase as? Phase.Recording ?: return
        phase = recording.copy(elapsedMs = durationMs)
        restartStallTimeout()
        checkStorage(durationMs)
    }

    private fun onFinished(cause: FinishCause) {
        val stopping = phase as? Phase.Stopping
        if (stopping != null) {
            save(stopping.reason)
            return
        }
        val reason = when (cause) {
            FinishCause.StorageFull -> StopReason.LowStorage
            FinishCause.SourceLost -> StopReason.CameraLost
            FinishCause.Requested, FinishCause.EncoderError, FinishCause.NoData -> StopReason.Error
        }
        enterStopping(reason)
        save(reason)
    }

    private fun checkStorage(durationMs: Long) {
        val current = attempt ?: return
        if (durationMs < current.nextStorageCheckMs) return
        current.nextStorageCheckMs = durationMs + STORAGE_CHECK_INTERVAL_MS
        scope.launch {
            val freeBytes = try {
                repository.freeBytes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not a reason to stop: if storage is really gone, the recorder reports it.
                return@launch
            }
            if (freeBytes < limits.minFreeToContinue && attempt === current && phase is Phase.Recording) {
                requestStop(StopReason.LowStorage)
            }
        }
    }

    private fun restartStallTimeout() {
        startTimeout(STALL_TIMEOUT) { requestStop(StopReason.CameraLost) }
    }

    /** At most one timeout runs; it always belongs to the current phase. */
    private fun startTimeout(after: Duration, action: suspend () -> Unit) {
        timeout?.cancel()
        timeout = scope.launch {
            delay(after)
            action()
        }
    }

    private companion object {
        val OPEN_TIMEOUT = 10.seconds
        val START_TIMEOUT = 5.seconds
        val STALL_TIMEOUT = 5.seconds
        val STOP_TIMEOUT = 5.seconds
        const val STORAGE_CHECK_INTERVAL_MS = 5_000L
    }
}
