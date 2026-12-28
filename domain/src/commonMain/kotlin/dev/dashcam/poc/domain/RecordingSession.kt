package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

data class RecordingLimits(
    val minFreeToStart: Long = 500_000_000,
    val minFreeToContinue: Long = 200_000_000,
    /** Below this, the oldest videos are deleted while recording. */
    val cleanBelow: Long = 400_000_000,
    /** How much should be free after deleting, also when too little was free to start. */
    val cleanUntil: Long = 600_000_000,
    /**
     * While recording, videos are only deleted if together they make room for this much more. Less
     * than the default clip length: clips are often smaller than estimated, and one must be enough.
     */
    val leastGain: Duration = 2.minutes,
)

/**
 * The recording state machine. It outlives any screen, so a recording is always finalised and
 * saved, whatever the user does meanwhile.
 *
 * Every function must be called on the single main thread that [scope] also runs on.
 */
class RecordingSession(
    private val recorder: VideoRecorder,
    private val repository: RecordingRepository,
    private val background: BackgroundCapture,
    private val cleanup: VideoCleanup,
    private val settings: StateFlow<AppSettings>,
    private val scope: CoroutineScope,
    private val limits: RecordingLimits = RecordingLimits(),
    /** How long opening the camera waits until it is known how hot the phone is, so that it need not be opened twice. */
    private val heatPatience: Duration = Duration.ZERO,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    /** One press of the record button, until its files are saved or discarded. */
    private class Attempt(val canRecordSound: Boolean) {
        /** The first clip; the recorder names the whole recording after it. */
        var draft: RecordingDraft? = null

        /** Clips the recorder may still be writing, oldest first. */
        val openClips = mutableListOf<RecordingDraft>()

        /** Finished clips that are being saved while the recording goes on. */
        val clipJobs = mutableListOf<Job>()
        val waitingClips = mutableSetOf<String>()
        var isAnySaved = false
        var isRecorderStarted = false

        /**
         * When it began. A recording that starts again has sound for the same reason: only then does Android let it use
         * the microphone behind another app.
         */
        var wasSoundWanted = false
        var background = Background.NotRequested
        var nextStorageCheckMs = STORAGE_CHECK_INTERVAL_MS
        var isCheckingStorage = false

        /** By the last check. */
        var hasEnoughSpace = false
        var space = SpaceReport()
        var roomJob: Job? = null

        /** Set when the camera cannot be used again without reopening it. */
        var cameraProblem: CameraProblem? = null
            private set

        /** The files are being saved or discarded; nothing can change the outcome any more. */
        var isFinishing = false

        /** See [startAgain]. False as soon as somebody wants the recording to end. */
        var canStartAgain = true
        var hasStartedAgain = false

        /** See [goOnWithRearOnly]. */
        var hasTriedRearOnly = false

        /** While the cameras are being changed. Then it hears what the recorder says. */
        var change: CameraChange? = null
        var changeJob: Job? = null

        /** When the recorder last said that it has pictures. */
        var lastPictures: TimeMark? = null

        /** One failure can be reported several times; the first specific cause is the useful one. */
        fun reportCameraProblem(problem: CameraProblem) {
            if (cameraProblem == null || cameraProblem == CameraProblem.Unknown) cameraProblem = problem
        }

        fun forgetCameraProblem() {
            cameraProblem = null
        }
    }

    private enum class RateAnswer { None, Coming, Known }

    private enum class Background { NotRequested, Requested, Held, Unavailable }

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private var cameraWanted = false
    private var isAppVisible = true

    /** The recorder is opening the camera again by itself. */
    private val isReopening = MutableStateFlow(false)
    private var openedConfig: CameraConfig? = null

    /** In the middle of a trip, by [ChangeSteps]. */
    private var isOpenedByChange = false
    private var areBothInUse = false

    /** What a hot phone should record with. */
    private var automaticRate: Int? = null

    private val rateAnswer = MutableStateFlow(RateAnswer.None)
    private var opening: Job? = null

    /** The camera failed after "Record" was pressed. As long as its page is shown, that tells it. */
    private var isStartLost = false

    /** The camera did not work with it. Tried again when it is opened after having been off. */
    private var isAutomaticRateRefused = false

    /** Starts as the saved zoom; the camera may not be able to reach it. */
    private var wantedZoom = settings.value.zoom
    private var attempt: Attempt? = null
    private var preparation: Job? = null
    private var timeout: Job? = null

    private var phase: Phase
        get() = _state.value.phase
        set(value) {
            _state.value = _state.value.copy(phase = value)
        }

    init {
        scope.launch { recorder.events.collect(::onRecorderEvent) }
        scope.launch { settings.collect { if (phase == Phase.Ready) settle(cameraProblem = null) } }
        scope.launch { settings.map { it.recordSound }.distinctUntilChanged().collect { applySound() } }
        scope.launch { repository.lateCommits.collect { resolveSavedLater() } }
    }

    /** [wanted] means the record screen is visible and the camera permission is granted. */
    fun setCameraWanted(wanted: Boolean) {
        cameraWanted = wanted
        if (!wanted && isStartLost && phase is Phase.Failed) {
            _state.value = _state.value.copy(notice = Notice.NotSaved(StopReason.CameraLost))
        }
        when (phase) {
            Phase.CameraOff -> if (wanted) openCamera()
            Phase.Opening, Phase.Ready, is Phase.Failed -> if (!wanted) closeCamera(Phase.CameraOff)
            // A recording keeps the camera; what is wanted now matters when it ends.
            Phase.Starting, is Phase.Recording, is Phase.Stopping -> Unit
        }
    }

    /** Visible on any screen, not only the record screen. */
    fun setAppVisible(visible: Boolean) {
        isAppVisible = visible
        if (visible) return
        val current = activeAttempt() ?: return
        when {
            // Leaving never ends what may go on in the background, whatever it is doing right now.
            current.background == Background.Held -> Unit
            // Decided when the answer is there, see [prepare].
            current.background == Background.Requested -> Unit
            // Already ending, for a reason of its own.
            phase is Phase.Stopping -> current.canStartAgain = false
            !current.isRecorderStarted -> giveUp(current, StopReason.Background)
            else -> requestStop(StopReason.Background)
        }
    }

    /**
     * With sound if the user wants it and [canRecordSound], which is the permission. While the camera is still opening,
     * for the first time or because the phone got hot, the recording begins as soon as it is ready.
     */
    fun start(canRecordSound: Boolean) {
        when (phase) {
            Phase.Ready -> Unit
            Phase.Opening -> isReopening.value = true
            else -> return
        }
        val current = Attempt(canRecordSound)
        attempt = current
        isStartLost = false
        _state.value = _state.value.copy(phase = Phase.Starting, notice = null)
        expectStorage(current)
        val previous = preparation
        preparation = scope.launch { prepare(current, previous) }
    }

    fun stop() {
        if (phase == Phase.Starting || phase is Phase.Recording) {
            requestStop(StopReason.User)
        } else {
            activeAttempt()?.canStartAgain = false
        }
    }

    /** A ratio applies at once, also while recording. The lens can only change between recordings. */
    fun setZoom(zoom: Zoom) {
        val current = _state.value.zoom ?: return
        when {
            !zoom.usesSameLensAs(current.current) -> changeLens(zoom, current.capabilities)
            zoom is Zoom.Ratio -> {
                val ratio = Zoom.Ratio(current.capabilities.clamp(zoom.value))
                wantedZoom = ratio
                if (ratio == current.current) return
                recorder.setZoomRatio(ratio.value)
                _state.value = _state.value.copy(zoom = current.copy(current = ratio))
            }
        }
    }

    /** The phone is hot, and [setAutomaticRate] follows as soon as it is known what the camera can do. */
    fun expectAutomaticRate() {
        if (rateAnswer.value == RateAnswer.None) rateAnswer.value = RateAnswer.Coming
    }

    /**
     * Fewer pictures per second because the phone is hot, or null. Never changes a recording that is running.
     * [isHeatKnown]: false as long as nobody knows how hot the phone is.
     */
    fun setAutomaticRate(perSecond: Int?, isHeatKnown: Boolean = true) {
        if (perSecond != automaticRate) {
            automaticRate = perSecond
            showCoolRate()
            if (phase == Phase.Ready) settle(cameraProblem = null)
        }
        // Last, because the camera may be waiting for it.
        rateAnswer.value = if (isHeatKnown) RateAnswer.Known else RateAnswer.None
    }

    /**
     * Whether [goOnWithRearOnly] would do anything now. If only space or the permit is missing, that can change during
     * the recording.
     */
    val canGoOnWithRearOnly: Boolean
        get() {
            val current = activeAttempt() ?: return false
            return phase is Phase.Recording && areBothInUse && !isReopening.value && !current.hasTriedRearOnly &&
                // The user wanted one file.
                !_state.value.isOneFile &&
                // Without the permit, Android would refuse the camera.
                (isAppVisible || current.background == Background.Held) &&
                // Running out of space has a way of its own to end a recording, and the two must not meet.
                current.hasEnoughSpace && !current.isCheckingStorage
        }

    /**
     * Goes on without the front camera, in the same trip but with a gap, because the picture of both cannot be made
     * from one. Only once for each recording. [automaticRate]: fewer pictures per second for the rear camera, or null.
     */
    fun goOnWithRearOnly(automaticRate: Int?) {
        val current = activeAttempt() ?: return
        val both = openedConfig ?: return
        if (!canGoOnWithRearOnly) return
        current.hasTriedRearOnly = true
        val hasOwnRate = !both.isRateAutomatic && both.pictureRate == PictureRate.Low
        val isRateAutomatic = automaticRate != null && !hasOwnRate
        val rear = both.copy(
            dualLayout = null,
            pictureRate = if (hasOwnRate || isRateAutomatic) PictureRate.Low else PictureRate.Normal,
            isRateAutomatic = isRateAutomatic,
        )
        beginAgain(current, Restart.VeryHot)
        val change = CameraChange(ChangeSteps(current, rear, both), timeSource)
        current.change = change
        // For storage that never answers. Everything else ends in time by itself.
        startTimeout(CameraChange.LIMIT + 1.seconds) {
            endChange(current)
            requestStop(StopReason.Error)
        }
        current.changeJob = scope.launch { onChanged(current, change.run()) }
    }

    private inner class ChangeSteps(
        private val current: Attempt,
        private val rear: CameraConfig,
        private val both: CameraConfig,
    ) : CameraChange.Steps {
        override fun endRecording() = recorder.stop()

        override fun onRecordingEnded() = saveEndedClips(current)

        override fun open(cameras: CameraChange.Cameras) {
            val config = when (cameras) {
                // The main lens, because another view in the middle of a trip would be confusing.
                CameraChange.Cameras.Rear -> rear.copy(zoom = wantedZoom as? Zoom.Ratio ?: Zoom.Ratio(1f))
                CameraChange.Cameras.Both -> both.copy(zoom = wantedZoom)
            }
            openedConfig = config
            isOpenedByChange = true
            isReopening.value = true
            showCoolRate(used = null)
            recorder.openCamera(config)
        }

        override suspend fun record(): String {
            val draft = repository.createDraft(current.draft?.tripId)
            current.draft = draft
            current.openClips += draft
            startRecorder(current, draft)
            return draft.id
        }

        override fun close() {
            recorder.closeCamera()
            current.isRecorderStarted = false
        }
    }

    private fun onChanged(current: Attempt, result: CameraChange.Result) {
        // This runs in that job, which is over.
        current.changeJob = null
        endChange(current)
        when (result) {
            is CameraChange.Result.GoesOn -> goOn(current, result.cameras, result.pictures)
            CameraChange.Result.NotEnded -> enterStopping(current, StopReason.Error, patience = Duration.ZERO)
            is CameraChange.Result.Over -> {
                result.problem?.let(current::reportCameraProblem)
                requestStop(result.reason)
            }
        }
    }

    private fun goOn(current: Attempt, cameras: CameraChange.Cameras, pictures: CameraChange.Signal.Pictures) {
        val missingSeconds = pictures.missing.inWholeMilliseconds.let { (it + 500) / 1_000 }.toInt().coerceAtLeast(1)
        _state.value = _state.value.copy(
            phase = recordingOf(current, pictures.durationMs, pictures.sound),
            restart = null,
            isFrontCameraOff = cameras == CameraChange.Cameras.Rear,
            notice = when (cameras) {
                CameraChange.Cameras.Rear -> Notice.FrontCameraOff(missingSeconds)
                CameraChange.Cameras.Both -> Notice.BothCamerasAgain(missingSeconds)
            },
        )
        restartStallTimeout()
    }

    private fun endChange(current: Attempt) {
        current.changeJob?.cancel()
        current.changeJob = null
        current.change = null
    }

    private fun showCoolRate(used: Int? = _state.value.coolRate?.takeIf { it.isUsed }?.perSecond) {
        val wanted = automaticRate.takeIf { !isAutomaticRateRefused }
        val rate = used?.let { CoolRate(it, isUsed = true) } ?: wanted?.let { CoolRate(it, isUsed = false) }
        _state.value = _state.value.copy(coolRate = rate)
    }

    fun retry() {
        if (phase is Phase.Failed) openCamera()
    }

    fun dismissNotice() {
        _state.value = _state.value.copy(notice = null)
    }

    private fun changeLens(zoom: Zoom, capabilities: ZoomCapabilities) {
        if (phase != Phase.Ready) return
        if (zoom is Zoom.WideLens && !capabilities.hasWideLens) return
        wantedZoom = zoom
        recorder.closeCamera()
        openCamera()
    }

    private fun wantedConfig(): CameraConfig {
        val settings = settings.value
        val isRateAutomatic =
            settings.pictureRate == PictureRate.Normal && automaticRate != null && !isAutomaticRateRefused
        return CameraConfig(
            settings.videoQuality,
            wantedZoom,
            settings.dualLayout.takeIf { settings.cameraMode == CameraMode.FrontAndRear },
            if (isRateAutomatic) PictureRate.Low else settings.pictureRate,
            isRateAutomatic,
        )
    }

    private fun openCamera() {
        isStartLost = false
        isOpenedByChange = false
        isReopening.value = false
        awaitOpening()
        opening?.cancel()
        val settings = settings.value
        val canBeAutomatic = settings.coolChoice == CoolChoice.Automatic && settings.pictureRate == PictureRate.Normal
        if (heatPatience == Duration.ZERO || !canBeAutomatic || rateAnswer.value == RateAnswer.Known) {
            openWithConfig()
        } else {
            openedConfig = null
            opening = scope.launch {
                withTimeoutOrNull(heatPatience) { rateAnswer.first { it != RateAnswer.None } }
                if (rateAnswer.value == RateAnswer.Coming) {
                    withTimeoutOrNull(RATE_PATIENCE) { rateAnswer.first { it != RateAnswer.Coming } }
                }
                openWithConfig()
            }
        }
    }

    private fun openWithConfig() {
        val config = wantedConfig()
        openedConfig = config
        recorder.openCamera(config)
    }

    private fun awaitOpening() {
        _state.value = _state.value.copy(phase = Phase.Opening, zoom = null)
        showCoolRate(used = null)
        startTimeout(OPEN_TIMEOUT) { closeCamera(Phase.Failed(CameraProblem.Timeout)) }
    }

    private fun closeCamera(next: Phase) {
        timeout?.cancel()
        opening?.cancel()
        isReopening.value = false
        recorder.closeCamera()
        rateAnswer.value = RateAnswer.None
        _state.value = _state.value.copy(phase = next, zoom = null)
        isAutomaticRateRefused = false
        showCoolRate(used = null)
    }

    private fun expectStorage(current: Attempt) =
        startTimeout(START_TIMEOUT) { cancelPreparation(current, Notice::StorageUnavailable) }

    /** The attempt can be cancelled at every suspension, so each one is followed by a check. */
    private suspend fun prepare(current: Attempt, previous: Job?) {
        val draft = try {
            var freeBytes = repository.freeBytes()
            if (freeBytes < limits.minFreeToStart && !current.isFinishing) {
                // Deleting may take long, which is no storage fault.
                timeout?.cancel()
                makeRoom(current, below = limits.minFreeToStart) { free, deletable ->
                    free + deletable >= limits.minFreeToStart
                }
                if (current.isFinishing) return
                expectStorage(current)
                freeBytes = repository.freeBytes()
            }
            if (current.isFinishing) return
            if (freeBytes < limits.minFreeToStart) {
                val obstacle = cleanup.spaceObstacle()
                cancelPreparation(current) { space ->
                    // What was deleted did help, just not enough.
                    val isTrue = obstacle != SpaceObstacle.TooLittleToGain || space.deletedClips == 0
                    Notice.StorageLowCannotStart(space.copy(obstacle = obstacle.takeIf { isTrue }))
                }
                return
            }
            repository.createDraft()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            cancelPreparation(current, Notice::StorageUnavailable)
            return
        }
        if (current.isFinishing) {
            discard(draft)
            return
        }
        current.draft = draft
        current.openClips += draft
        // A slow background start must not be mistaken for a storage fault.
        expectStart(current)
        // A cancelled attempt may still be waiting for its permit, and its release would take ours.
        previous?.join()
        if (current.isFinishing) return
        current.background = Background.Requested
        val wantsSound = settings.value.recordSound
        val isHeld = background.acquire(current.canRecordSound && wantsSound)
        if (current.isFinishing) {
            background.release()
            return
        }
        // From here on, the end of the attempt gives it back.
        current.background = if (isHeld) Background.Held else Background.Unavailable
        if (!isHeld && !isAppVisible) {
            giveUp(current, StopReason.Background)
            return
        }
        awaitCamera(current)
        if (current.isFinishing) return
        current.wasSoundWanted = wantsSound && settings.value.recordSound
        startRecorder(current, draft)
    }

    private fun startRecorder(current: Attempt, draft: RecordingDraft) {
        current.isRecorderStarted = true
        val clipLength = settings.value.clipLength.duration
        _state.value = _state.value.copy(
            currentTripId = draft.tripId,
            recordingStartMs = draft.startMs,
            isOneFile = clipLength == null,
        )
        val withAudio = current.canRecordSound && current.wasSoundWanted
        recorder.start(draft, withAudio, isMuted = !settings.value.recordSound, clipLength)
    }

    private fun expectStart(current: Attempt) = startTimeout(START_TIMEOUT) {
        if (current.isRecorderStarted) {
            requestStop(StopReason.Error)
        } else {
            giveUp(current, StopReason.Error) { Notice.NotSaved(StopReason.Error, it) }
        }
    }

    /**
     * The camera delivered nothing at the lower picture rate and is being opened with the usual one. With another app in
     * front nobody would see that the recording has ended, so the trip goes on by itself, but only once.
     */
    private fun startAgain(current: Attempt) {
        current.canStartAgain = false
        beginAgain(current, Restart.NoPictures)
        saveEndedClips(current)
        expectStart(current)
        preparation = scope.launch { prepareAgain(current) }
    }

    private fun beginAgain(current: Attempt, reason: Restart) {
        current.hasStartedAgain = true
        current.nextStorageCheckMs = STORAGE_CHECK_INTERVAL_MS
        _state.value = _state.value.let {
            it.copy(
                phase = Phase.Starting,
                restart = reason,
                // Until there is a new recording, a saved moment belongs to the end of the old one.
                recordingStartMs = it.recordingStartMs?.plus(it.phase.recordedMs),
                earlierMs = it.tripMs,
            )
        }
    }

    /** The recorder writes to none of them any more. Those without any footage are dropped. */
    private fun saveEndedClips(current: Attempt) {
        current.isRecorderStarted = false
        val endedClips = current.openClips.toList()
        current.openClips.clear()
        current.clipJobs += scope.launch { endedClips.forEach { commit(current, it) } }
    }

    private suspend fun prepareAgain(current: Attempt) {
        // First, because the clip is named after the time it is created.
        awaitCamera(current)
        if (current.isFinishing) return
        val draft = try {
            repository.createDraft(current.draft?.tripId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            giveUp(current, StopReason.Error)
            return
        }
        if (current.isFinishing) {
            discard(draft)
            return
        }
        current.draft = draft
        current.openClips += draft
        startRecorder(current, draft)
    }

    /** The user could start before it was known that the camera is not ready after all. */
    private suspend fun awaitCamera(current: Attempt) {
        if (current.isFinishing || !isReopening.value) return
        startTimeout(OPEN_TIMEOUT) {
            current.reportCameraProblem(CameraProblem.Timeout)
            isReopening.value = false
            giveUp(current, StopReason.CameraLost)
        }
        // A cancelled attempt changes the state as well, and must not keep its permit until the camera is ready.
        combine(isReopening, _state) { isReopening, _ -> !isReopening || current.isFinishing }.first { it }
        if (!current.isFinishing) expectStart(current)
    }

    /** Ends an attempt whose recorder does not run. If it did before, there can be something to save. */
    private fun giveUp(
        current: Attempt,
        reason: StopReason,
        notice: (SpaceReport) -> Notice? = { startCancelled(reason, it) },
    ) = if (current.hasStartedAgain) save(current, reason) else cancelPreparation(current, notice)

    private fun startCancelled(reason: StopReason, space: SpaceReport): Notice? {
        // Somebody who has left the page believes that it records.
        if (reason != StopReason.User && (!isAppVisible || !cameraWanted)) return Notice.NotSaved(reason, space)
        isStartLost = reason != StopReason.User
        return if (space.deletedClips > 0) Notice.StartCancelled(space) else null
    }

    private fun cancelPreparation(current: Attempt, notice: (SpaceReport) -> Notice?) {
        finish(current) {
            current.draft?.let { discard(it) }
            notice(endMakingRoom(current))
        }
    }

    private suspend fun discard(draft: RecordingDraft) {
        try {
            repository.discard(draft)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Recovered at the next launch, which drops it if it is empty.
        }
    }

    private fun requestStop(reason: StopReason) {
        val current = activeAttempt() ?: return
        if (!current.isRecorderStarted) {
            giveUp(current, reason)
            return
        }
        enterStopping(current, reason)
        recorder.stop()
    }

    private fun enterStopping(current: Attempt, reason: StopReason, patience: Duration = STOP_TIMEOUT) {
        endChange(current)
        _state.value = _state.value.copy(phase = Phase.Stopping(reason, phase.recordedMs), restart = null)
        // The recorder may take a while to finish, and no more room is needed.
        current.roomJob?.cancel()
        if (reason == StopReason.CameraLost && !isReopening.value) current.reportCameraProblem(CameraProblem.Unknown)
        startTimeout(patience) {
            current.reportCameraProblem(CameraProblem.Timeout)
            recorder.closeCamera()
            delay(STOP_TIMEOUT)
            save(current, reason)
        }
    }

    /** Always commits, whatever happened: the repository judges the files, not the event. */
    private fun save(current: Attempt, reason: StopReason) {
        finish(current) {
            // Before the last clip is saved, which nobody has had the chance to keep.
            val isOnlyKeptLeft = reason == StopReason.LowStorage && cleanup.spaceObstacle() == SpaceObstacle.OnlyKeptLeft
            val space = endMakingRoom(current).copy(obstacle = SpaceObstacle.OnlyKeptLeft.takeIf { isOnlyKeptLeft })
            current.clipJobs.joinAll()
            current.openClips.forEach { commit(current, it) }
            when {
                current.waitingClips.isNotEmpty() ->
                    Notice.SavedLater(current.waitingClips.toSet(), reason, current.isAnySaved, space)
                current.isAnySaved -> Notice.Saved(reason, space)
                else -> Notice.NotSaved(reason, space)
            }
        }
    }

    private suspend fun commit(current: Attempt, clip: RecordingDraft) {
        try {
            if (repository.commit(clip) != null) current.isAnySaved = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            current.waitingClips += clip.id
        }
    }

    private fun onClipStarted(clip: RecordingDraft) {
        val current = activeAttempt() ?: return
        current.openClips += clip
    }

    /** A clip that cannot be saved yet is no reason to stop: it is tried again with the next one. */
    private fun onClipFinished(clip: RecordingDraft) {
        val current = activeAttempt() ?: return
        if (!current.openClips.remove(clip)) return
        current.clipJobs += scope.launch {
            if (current.waitingClips.isNotEmpty()) retryWaitingClips()
            commit(current, clip)
            // Apart from this job, which the end of the recording waits for.
            scope.launch { cleanup.runByAge() }
        }
    }

    private suspend fun retryWaitingClips() {
        try {
            repository.recoverInterrupted()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Still waiting; the gallery tries again as well.
        }
    }

    /**
     * Ends an attempt: first the files, then the notice, then the camera, and the background
     * permit last, because the process may not live long without it.
     */
    private fun finish(current: Attempt, settleFiles: suspend () -> Notice?) {
        if (current.isFinishing) return
        current.isFinishing = true
        endChange(current)
        timeout?.cancel()
        scope.launch {
            val notice = settleFiles()
            attempt = null
            _state.value = _state.value.copy(
                notice = notice,
                currentTripId = null,
                recordingStartMs = null,
                isOneFile = false,
                restart = null,
                earlierMs = 0,
                isFrontCameraOff = false,
            )
            resolveSavedLater()
            settle(current.cameraProblem)
            // While the request is still running, prepare() releases it when it returns.
            if (current.background == Background.Held || current.background == Background.Unavailable) {
                background.release()
            }
        }
    }

    private fun resolveSavedLater() {
        val notice = _state.value.notice as? Notice.SavedLater ?: return
        val results = notice.recordingIds.map { repository.lateCommits.value[it] ?: LateCommit.Waiting }
        if (LateCommit.Waiting in results) return
        val isAnySaved = notice.isPartlySaved || LateCommit.Saved in results
        val outcome =
            if (isAnySaved) Notice.Saved(notice.reason, notice.space) else Notice.NotSaved(notice.reason, notice.space)
        _state.value = _state.value.copy(notice = outcome)
    }

    private fun settle(cameraProblem: CameraProblem?) {
        when {
            !cameraWanted -> closeCamera(Phase.CameraOff)
            cameraProblem != null -> closeCamera(Phase.Failed(cameraProblem))
            // After a change of cameras it can be open with another lens than the one that is wanted.
            isOpenedByChange || openedConfig?.copy(zoom = wantedZoom) != wantedConfig() -> {
                recorder.closeCamera()
                openCamera()
            }
            isReopening.value -> awaitOpening()
            else -> phase = Phase.Ready
        }
    }

    private fun activeAttempt(): Attempt? = attempt?.takeIf { !it.isFinishing }

    private fun onRecorderEvent(event: RecorderEvent) {
        when (event) {
            is RecorderEvent.CameraReady -> onCameraReady(event)
            is RecorderEvent.CameraFailed -> onCameraFailed(event.problem)
            RecorderEvent.CameraReopens -> onCameraReopens()
            is RecorderEvent.Started -> if (isCurrent(event.draftId)) onStarted(event.sound)
            is RecorderEvent.Progress -> if (isCurrent(event.draftId)) onProgress(event.durationMs, event.sound)
            is RecorderEvent.ClipStarted -> if (isCurrent(event.draftId)) onClipStarted(event.clip)
            is RecorderEvent.ClipFinished -> if (isCurrent(event.draftId)) onClipFinished(event.clip)
            is RecorderEvent.Finished -> if (isCurrent(event.draftId)) onFinished(event.cause)
        }
    }

    private fun isCurrent(draftId: String) = activeAttempt()?.draft?.id == draftId

    /** During a start or a recording this only matters for what follows: see [awaitCamera] and [settle]. */
    private fun onCameraReopens() {
        isReopening.value = true
        showCoolRate(used = null)
        attempt?.forgetCameraProblem()
        attempt?.change?.tell(CameraChange.Signal.Reopens)
        if (phase == Phase.Opening || phase == Phase.Ready) awaitOpening()
    }

    private fun onCameraReady(event: RecorderEvent.CameraReady) {
        val isOpening = phase == Phase.Opening
        if (!isOpening && !isReopening.value) return
        val change = attempt?.change
        val asksForBoth = openedConfig?.dualLayout != null
        // Can only be about both cameras before they were closed.
        if (change != null && event.usesBothCameras && !asksForBoth) return
        val capabilities = event.zoom
        val picturesPerSecond = event.picturesPerSecond
        areBothInUse = event.usesBothCameras
        isReopening.value = false
        openedConfig?.takeIf { it.isRateAutomatic }?.let { config ->
            if (picturesPerSecond == null) {
                // In the middle of a trip it says nothing about the cameras that the next one uses.
                if (change == null || asksForBoth) isAutomaticRateRefused = true
                openedConfig = config.copy(pictureRate = PictureRate.Normal, isRateAutomatic = false)
            }
            showCoolRate(used = picturesPerSecond)
        }
        val current = when (val zoom = wantedZoom) {
            is Zoom.Ratio -> Zoom.Ratio(capabilities.clamp(zoom.value))
            Zoom.WideLens -> if (capabilities.hasWideLens && change == null) zoom else Zoom.Ratio(1f)
        }
        // With both cameras the wide lens is only unavailable for now, so the choice is kept.
        if (wantedZoom is Zoom.WideLens && !asksForBoth && change == null) wantedZoom = current
        _state.value = _state.value.copy(zoom = ZoomState(current, capabilities))
        if (isOpening) {
            timeout?.cancel()
            settle(cameraProblem = null)
        } else if (current is Zoom.Ratio) {
            // A start waits for the camera, and the zoom could be changed while there was none to take it.
            recorder.setZoomRatio(current.value)
        }
        change?.tell(CameraChange.Signal.Ready)
    }

    private fun onCameraFailed(problem: CameraProblem) {
        attempt?.change?.let {
            it.tell(CameraChange.Signal.Failed(problem))
            return
        }
        isReopening.value = false
        when (phase) {
            Phase.Opening, Phase.Ready -> closeCamera(Phase.Failed(problem))
            Phase.Starting, is Phase.Recording, is Phase.Stopping -> {
                val current = attempt ?: return
                current.reportCameraProblem(problem)
                when {
                    current.isFinishing || phase is Phase.Stopping -> Unit
                    current.isRecorderStarted -> requestStop(StopReason.CameraLost)
                    else -> giveUp(current, StopReason.CameraLost)
                }
            }
            Phase.CameraOff, is Phase.Failed -> Unit
        }
    }

    private fun onStarted(sound: RecordedSound) {
        val current = activeAttempt() ?: return
        // A change of the cameras has only worked when there are pictures.
        if (phase != Phase.Starting || current.change != null) return
        if (current.hasStartedAgain) _state.value = _state.value.copy(notice = Notice.StartedAgain, restart = null)
        phase = recordingOf(current, elapsedMs = 0, sound)
        restartStallTimeout()
    }

    private fun recordingOf(current: Attempt, elapsedMs: Long, sound: RecordedSound) = Phase.Recording(
        elapsedMs,
        soundOf(current, sound),
        continuesInBackground = current.background == Background.Held,
    )

    private fun onProgress(durationMs: Long, sound: RecordedSound) {
        val current = activeAttempt() ?: return
        val missing = current.lastPictures?.elapsedNow()?.minus(durationMs.milliseconds)
        current.lastPictures = timeSource.markNow()
        val draftId = current.draft?.id
        val change = current.change
        if (change != null && draftId != null && missing != null) {
            change.tell(CameraChange.Signal.Pictures(draftId, durationMs, sound, missing))
            return
        }
        val recording = phase as? Phase.Recording ?: return
        phase = recording.copy(elapsedMs = durationMs, sound = soundOf(current, sound))
        restartStallTimeout()
        checkStorage(durationMs)
    }

    private fun soundOf(current: Attempt, recorded: RecordedSound) =
        soundOf(recorded, current.wasSoundWanted, isWanted = settings.value.recordSound)

    /** The user can change it at any time, from any screen. */
    private fun applySound() {
        if (activeAttempt()?.isRecorderStarted == true) recorder.setMuted(!settings.value.recordSound)
    }

    private fun onFinished(cause: FinishCause) {
        val current = activeAttempt() ?: return
        current.change?.let {
            current.isRecorderStarted = false
            it.tell(CameraChange.Signal.Ended(current.draft?.id.orEmpty(), cause))
            return
        }
        val stopping = phase as? Phase.Stopping
        val isFailure = stopping == null || stopping.reason == StopReason.CameraLost || stopping.reason == StopReason.Error
        if (cause == FinishCause.NothingAtLowRate && isFailure && current.canStartAgain) {
            startAgain(current)
            return
        }
        if (stopping != null) {
            save(current, stopping.reason)
            return
        }
        val reason = when (cause) {
            FinishCause.StorageFull -> StopReason.LowStorage
            FinishCause.SourceLost, FinishCause.NothingAtLowRate -> StopReason.CameraLost
            FinishCause.Requested, FinishCause.EncoderError, FinishCause.NoData -> StopReason.Error
        }
        enterStopping(current, reason)
        save(current, reason)
    }

    /** One check at a time, however long it takes; the next one comes an interval after it ended. */
    private fun checkStorage(durationMs: Long) {
        val current = activeAttempt() ?: return
        if (current.isCheckingStorage || durationMs < current.nextStorageCheckMs) return
        current.isCheckingStorage = true
        scope.launch {
            try {
                current.hasEnoughSpace = false
                val freeBytes = repository.freeBytes()
                current.hasEnoughSpace = freeBytes >= limits.cleanBelow
                when {
                    !isRecording(current) -> Unit
                    freeBytes < limits.minFreeToContinue -> requestStop(StopReason.LowStorage)
                    freeBytes < limits.cleanBelow -> makeRoom(current, below = limits.cleanBelow) { _, deletable ->
                        // The selected quality may already be another one, for the next recording.
                        val quality = openedConfig?.quality ?: settings.value.videoQuality
                        deletable >= quality.bytesFor(limits.leastGain)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not a reason to stop: if storage is really gone, the recorder reports it.
            }
            val elapsedMs = (phase as? Phase.Recording)?.elapsedMs ?: durationMs
            current.nextStorageCheckMs = elapsedMs + STORAGE_CHECK_INTERVAL_MS
            current.isCheckingStorage = false
        }
    }

    private fun isRecording(current: Attempt) = activeAttempt() === current && phase is Phase.Recording

    /** Ends with the attempt; a failure must not end anything else. */
    private suspend fun makeRoom(current: Attempt, below: Long, isWorthIt: (Long, Long) -> Boolean) = supervisorScope {
        val job = async {
            cleanup.makeRoom(below, limits.cleanUntil, _state.value.currentTripId, isWorthIt) {
                current.space = SpaceReport(
                    deletedClips = current.space.deletedClips + 1,
                    includesThisTrip = current.space.includesThisTrip || it.tripId == current.draft?.tripId,
                )
            }
        }
        current.roomJob = job
        job.await()
    }

    /** Waits at most for the video that is just being deleted, so that the count is right. */
    private suspend fun endMakingRoom(current: Attempt): SpaceReport {
        current.roomJob?.cancelAndJoin()
        return current.space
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
        /** The recorder may need several attempts, each with less asked of the camera. */
        val OPEN_TIMEOUT = 15.seconds
        val START_TIMEOUT = 5.seconds

        /** The camera has to be looked at before it opens anyway, so little of this is lost. */
        val RATE_PATIENCE = 1.seconds
        val STALL_TIMEOUT = 5.seconds
        val STOP_TIMEOUT = 5.seconds
        const val STORAGE_CHECK_INTERVAL_MS = 5_000L
    }
}
