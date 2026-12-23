package dev.dashcam.poc.data

import androidx.camera.core.CameraState
import androidx.camera.video.VideoRecordEvent
import androidx.lifecycle.Observer
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.RecorderEvent

/** Turns the camera states of one opening into events. */
internal class CameraStateObserver(private val emit: (RecorderEvent) -> Unit) : Observer<CameraState> {
    /**
     * The value delivered while subscribing always describes the previous opening, because the
     * current one can only report through the main thread later.
     */
    var isSubscribing = true
    private var isReady = false

    override fun onChanged(value: CameraState) {
        if (isSubscribing) return
        val problem = value.error?.let { problemFor(it.code) }
        if (problem != null) {
            emit(RecorderEvent.CameraFailed(problem))
        } else if (value.type == CameraState.Type.OPEN && !isReady) {
            isReady = true
            emit(RecorderEvent.CameraReady)
        }
    }
}

/** Null for errors CameraX recovers from; the session's timeouts cover failed recovery. */
internal fun problemFor(errorCode: Int): CameraProblem? = when (errorCode) {
    CameraState.ERROR_OTHER_RECOVERABLE_ERROR -> null
    CameraState.ERROR_CAMERA_IN_USE,
    CameraState.ERROR_MAX_CAMERAS_IN_USE,
    -> CameraProblem.InUse
    CameraState.ERROR_CAMERA_DISABLED,
    CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED,
    -> CameraProblem.Disabled
    else -> CameraProblem.Unknown
}

internal fun finishCauseFor(error: Int): FinishCause = when (error) {
    VideoRecordEvent.Finalize.ERROR_NONE -> FinishCause.Requested
    VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> FinishCause.StorageFull
    VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> FinishCause.SourceLost
    VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> FinishCause.NoData
    else -> FinishCause.EncoderError
}
