package dev.dashcam.poc.data

import androidx.camera.core.CameraState
import androidx.camera.video.VideoRecordEvent.Finalize
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.RecorderEvent
import kotlin.test.Test
import kotlin.test.assertEquals

class CameraXMappingTest {
    private val events = mutableListOf<RecorderEvent>()
    private val observer = CameraStateObserver { events += it }

    private fun state(type: CameraState.Type, error: Int? = null): CameraState =
        CameraState.create(type, error?.let { CameraState.StateError.create(it) })

    @Test
    fun valueDeliveredWhileSubscribingIsIgnored() {
        listOf(
            state(CameraState.Type.OPEN),
            state(CameraState.Type.CLOSED, CameraState.ERROR_CAMERA_IN_USE),
        ).forEach { previousOpening ->
            events.clear()
            val observer = CameraStateObserver { events += it }
            observer.onChanged(previousOpening)
            assertEquals(emptyList(), events)
            observer.isSubscribing = false
            observer.onChanged(state(CameraState.Type.CLOSED))
            observer.onChanged(state(CameraState.Type.OPENING))
            assertEquals(emptyList(), events)
            observer.onChanged(state(CameraState.Type.OPEN))
            assertEquals(listOf<RecorderEvent>(RecorderEvent.CameraReady), events)
        }
    }

    @Test
    fun readyIsReportedOnceAndFailuresAlways() {
        observer.isSubscribing = false
        observer.onChanged(state(CameraState.Type.OPEN))
        observer.onChanged(state(CameraState.Type.OPENING, CameraState.ERROR_OTHER_RECOVERABLE_ERROR))
        observer.onChanged(state(CameraState.Type.OPEN))
        observer.onChanged(state(CameraState.Type.PENDING_OPEN, CameraState.ERROR_CAMERA_IN_USE))
        assertEquals(
            listOf(RecorderEvent.CameraReady, RecorderEvent.CameraFailed(CameraProblem.InUse)),
            events,
        )
    }

    @Test
    fun mapsCameraErrors() {
        val expected = mapOf(
            CameraState.ERROR_OTHER_RECOVERABLE_ERROR to null,
            CameraState.ERROR_CAMERA_IN_USE to CameraProblem.InUse,
            CameraState.ERROR_MAX_CAMERAS_IN_USE to CameraProblem.InUse,
            CameraState.ERROR_CAMERA_DISABLED to CameraProblem.Disabled,
            CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED to CameraProblem.Disabled,
            CameraState.ERROR_CAMERA_FATAL_ERROR to CameraProblem.Unknown,
            CameraState.ERROR_STREAM_CONFIG to CameraProblem.Unknown,
            CameraState.ERROR_CAMERA_REMOVED to CameraProblem.Unknown,
        )
        expected.forEach { (code, problem) -> assertEquals(problem, problemFor(code), "$code") }
    }

    @Test
    fun mapsRecordingErrors() {
        val expected = mapOf(
            Finalize.ERROR_NONE to FinishCause.Requested,
            Finalize.ERROR_INSUFFICIENT_STORAGE to FinishCause.StorageFull,
            Finalize.ERROR_SOURCE_INACTIVE to FinishCause.SourceLost,
            Finalize.ERROR_NO_VALID_DATA to FinishCause.NoData,
            Finalize.ERROR_ENCODING_FAILED to FinishCause.EncoderError,
            Finalize.ERROR_RECORDER_ERROR to FinishCause.EncoderError,
            Finalize.ERROR_UNKNOWN to FinishCause.EncoderError,
        )
        expected.forEach { (error, cause) -> assertEquals(cause, finishCauseFor(error), "$error") }
    }
}
