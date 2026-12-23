package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.Flow

/** The camera and its encoder. Call on the main thread. */
interface VideoRecorder {
    /** For a single collector; no event is dropped. */
    val events: Flow<RecorderEvent>

    fun openCamera(quality: VideoQuality)

    /** Idempotent. Forces finalisation if a recording is running. */
    fun closeCamera()

    /** Failures are reported as [RecorderEvent.Finished], never thrown. */
    fun start(draft: RecordingDraft, withAudio: Boolean)

    /** Idempotent. [RecorderEvent.Finished] follows once the file is complete. */
    fun stop()
}

sealed interface RecorderEvent {
    data object CameraReady : RecorderEvent
    data class CameraFailed(val problem: CameraProblem) : RecorderEvent
    data class Started(val draftId: String, val hasAudio: Boolean) : RecorderEvent
    data class Progress(val draftId: String, val durationMs: Long, val hasAudio: Boolean) : RecorderEvent
    data class Finished(val draftId: String, val cause: FinishCause) : RecorderEvent
}

enum class FinishCause { Requested, StorageFull, SourceLost, EncoderError, NoData }
