package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

data class CameraConfig(
    val quality: VideoQuality,
    val zoom: Zoom,
    /** Null for the rear camera only. */
    val dualLayout: DualLayout? = null,
    val pictureRate: PictureRate = PictureRate.Normal,
    /**
     * [pictureRate] was not chosen by the user. Then the camera must have delivered pictures with it before it counts
     * as ready, so that this can never cost a recording.
     */
    val isRateAutomatic: Boolean = false,
)

/** The camera and its encoder. Call on the main thread. */
interface VideoRecorder {
    /** For a single collector; no event is dropped. */
    val events: Flow<RecorderEvent>

    /**
     * A wide lens that cannot be opened is replaced by the main one, without zoom. Phones that
     * cannot use both cameras open the rear one. [PictureRate.Low] is ignored where there is no such
     * rate, see [CameraCapabilities.lowPictureRate], and where the camera does not open with it.
     */
    fun openCamera(config: CameraConfig)

    /** Takes effect on the running camera, also while recording. Ignored while it is closed. */
    fun setZoomRatio(ratio: Float)

    /** Idempotent. Forces finalisation if a recording is running. */
    fun closeCamera()

    /**
     * Goes on in another file after each [clipLength]; null keeps everything in one. Failures are
     * reported as [RecorderEvent.Finished], never thrown. With [isMuted], it records silence from its first moment on,
     * until [setMuted].
     */
    fun start(draft: RecordingDraft, withAudio: Boolean, isMuted: Boolean, clipLength: Duration?)

    /**
     * Records silence instead of sound, without a gap. Allowed from [start] on, and ignored when no
     * recording with sound is running.
     */
    fun setMuted(muted: Boolean)

    /** Idempotent. [RecorderEvent.Finished] follows once the file is complete. */
    fun stop()
}

/** Every `draftId` is that of the draft the recording was started with, whichever clip is being written. */
sealed interface RecorderEvent {
    /** [ZoomCapabilities.hasWideLens] is also false when the wide lens turned out not to work. */
    data class CameraReady(
        val zoom: ZoomCapabilities,
        /** What the camera was asked for. Null if it decides itself, as with [PictureRate.Normal]. */
        val picturesPerSecond: Int? = null,
        /** False if only one was asked for, or if the phone cannot use both. */
        val usesBothCameras: Boolean = false,
    ) : RecorderEvent
    data class CameraFailed(val problem: CameraProblem) : RecorderEvent

    /**
     * The camera did not work and is being opened in another way, without having been asked to. [CameraReady] or
     * [CameraFailed] follows, and until then nothing can be recorded.
     */
    data object CameraReopens : RecorderEvent
    data class Started(val draftId: String, val sound: RecordedSound) : RecorderEvent
    data class Progress(val draftId: String, val durationMs: Long, val sound: RecordedSound) : RecorderEvent

    /** The next clip has begun; the one before it can still change until its [ClipFinished]. */
    data class ClipStarted(val draftId: String, val clip: RecordingDraft) : RecorderEvent

    /** Sent for every clip but the last, whose file is complete with [Finished]. */
    data class ClipFinished(val draftId: String, val clip: RecordingDraft) : RecorderEvent
    data class Finished(val draftId: String, val cause: FinishCause) : RecorderEvent
}

enum class FinishCause {
    Requested,
    StorageFull,
    SourceLost,
    EncoderError,
    NoData,

    /**
     * Fewer pictures were asked for and none came, for no other known reason. The recorder opens the camera again with
     * the usual rate, see [RecorderEvent.CameraReopens].
     */
    NothingAtLowRate,
}
