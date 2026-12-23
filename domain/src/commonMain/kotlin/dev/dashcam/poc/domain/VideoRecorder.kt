package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.Flow

data class CameraConfig(
    val quality: VideoQuality,
    val zoom: Zoom,
    /** Null for the rear camera only. */
    val dualLayout: DualLayout? = null,
)

/** The camera and its encoder. Call on the main thread. */
interface VideoRecorder {
    /** For a single collector; no event is dropped. */
    val events: Flow<RecorderEvent>

    /**
     * A wide lens that cannot be opened is replaced by the main one, without zoom. Phones that
     * cannot use both cameras open the rear one.
     */
    fun openCamera(config: CameraConfig)

    /** Takes effect on the running camera, also while recording. Ignored while it is closed. */
    fun setZoomRatio(ratio: Float)

    /** Idempotent. Forces finalisation if a recording is running. */
    fun closeCamera()

    /** Failures are reported as [RecorderEvent.Finished], never thrown. */
    fun start(draft: RecordingDraft, withAudio: Boolean)

    /** Idempotent. [RecorderEvent.Finished] follows once the file is complete. */
    fun stop()
}

sealed interface RecorderEvent {
    /** [ZoomCapabilities.hasWideLens] is also false when the wide lens turned out not to work. */
    data class CameraReady(val zoom: ZoomCapabilities) : RecorderEvent
    data class CameraFailed(val problem: CameraProblem) : RecorderEvent
    data class Started(val draftId: String, val hasAudio: Boolean) : RecorderEvent
    data class Progress(val draftId: String, val durationMs: Long, val hasAudio: Boolean) : RecorderEvent
    data class Finished(val draftId: String, val cause: FinishCause) : RecorderEvent
}

enum class FinishCause { Requested, StorageFull, SourceLost, EncoderError, NoData }
