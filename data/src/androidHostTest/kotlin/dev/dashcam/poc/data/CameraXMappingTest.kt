package dev.dashcam.poc.data

import androidx.camera.core.CameraState
import androidx.camera.video.AudioStats
import androidx.camera.video.VideoRecordEvent.Finalize
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.RecordedSound
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.ZoomCapabilities
import kotlin.test.Test
import kotlin.test.assertEquals

class CameraXMappingTest {
    private val zoom = ZoomCapabilities(min = 1f, max = 10f, hasWideLens = false)
    private val events = mutableListOf<RecorderEvent>()
    private val observer = CameraStateObserver(zoom) { events += it }

    private fun state(type: CameraState.Type, error: Int? = null): CameraState =
        CameraState.create(type, error?.let { CameraState.StateError.create(it) })

    @Test
    fun valueDeliveredWhileSubscribingIsIgnored() {
        listOf(
            state(CameraState.Type.OPEN),
            state(CameraState.Type.CLOSED, CameraState.ERROR_CAMERA_IN_USE),
        ).forEach { previousOpening ->
            events.clear()
            val observer = CameraStateObserver(zoom) { events += it }
            observer.onChanged(previousOpening)
            assertEquals(emptyList(), events)
            observer.isSubscribing = false
            observer.onChanged(state(CameraState.Type.CLOSED))
            observer.onChanged(state(CameraState.Type.OPENING))
            assertEquals(emptyList(), events)
            observer.onChanged(state(CameraState.Type.OPEN))
            assertEquals(listOf<RecorderEvent>(RecorderEvent.CameraReady(zoom)), events)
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
            listOf(RecorderEvent.CameraReady(zoom), RecorderEvent.CameraFailed(CameraProblem.InUse)),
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

    @Test
    fun viewAngleOfKnownLenses() {
        // A full-frame sensor behind the usual 24 mm and 50 mm lenses.
        assertEquals(73.7, LensGeometry(sensorWidthMm = 36f, focalLengthMm = 24f).viewAngleDegrees, 0.1)
        assertEquals(39.6, LensGeometry(sensorWidthMm = 36f, focalLengthMm = 50f).viewAngleDegrees, 0.1)
    }

    /** As reported by a POCO X3 NFC, whose main sensor is not really 14.8 mm wide. */
    private val main = LensGeometry(sensorWidthMm = 14.797f, focalLengthMm = 5.43f)
    private val lenses = mapOf(
        "21 wide" to LensGeometry(4.208f, 1.86f),
        "22 macro" to LensGeometry(2.8f, 1.915f),
        "61 main and depth" to main,
        "100 main again" to main,
        "unknown" to null,
    )

    private fun widest(ids: Collection<String>) = findWideLens(main, ids.toList()) { lenses[it] }

    @Test
    fun wideLensIsFoundAmongCopiesOfTheMainOne() = assertEquals("21 wide", widest(lenses.keys))

    @Test
    fun withoutAWideLensNoneIsOffered() {
        assertEquals(null, widest(lenses.keys - "21 wide"))
        assertEquals(null, widest(emptyList()))
    }

    @Test
    fun widestOfSeveralIsChosen() {
        val several = mapOf("wide" to LensGeometry(4f, 1.9f), "wider" to LensGeometry(4f, 1.5f))
        assertEquals("wider", findWideLens(main, several.keys.toList()) { several[it] })
    }

    @Test
    fun theLowRateIs15OrElseTheHighestBelowTheNormalOne() {
        assertEquals(15..15, lowRateOf(listOf(8..30, 30..30, 20..20, 15..15, 24..24)))
        assertEquals(24..24, lowRateOf(listOf(30..30, 20..20, 7..24, 24..24, 10..15)))
        assertEquals(7..20, lowRateOf(listOf(7..30, 7..20, 5..10)))
    }

    @Test
    fun withoutAFittingRangeThereIsNoLowRate() {
        assertEquals(null, lowRateOf(listOf(30..30)))
        // May go low, but does so only in the dark.
        assertEquals(null, lowRateOf(listOf(8..30, 15..30, 60..60)))
        assertEquals(null, lowRateOf(listOf(5..10, 14..14)))
        assertEquals(null, lowRateOf(emptyList()))
    }

    @Test
    fun camerasThatRecordTogetherNeedTheSameRange() {
        val rear = listOf(15..15, 20..20, 7..30, 30..30)
        assertEquals(15..15, commonLowRateOf(listOf(rear, listOf(30..30, 15..15))))
        // Not 15, which only the rear one has.
        assertEquals(20..20, commonLowRateOf(listOf(rear, listOf(20..20, 5..15, 30..30))))
        assertEquals(null, commonLowRateOf(listOf(rear, listOf(15..30, 30..30))))
        assertEquals(null, commonLowRateOf(listOf(rear, emptyList())))
        assertEquals(15..15, commonLowRateOf(listOf(rear)))
        assertEquals(null, commonLowRateOf(emptyList()))
    }

    @Test
    fun audioStatesSayWhatIsRecorded() {
        assertEquals(RecordedSound.On, recordedSoundFor(AudioStats.AUDIO_STATE_ACTIVE))
        assertEquals(RecordedSound.Muted, recordedSoundFor(AudioStats.AUDIO_STATE_MUTED))
        assertEquals(RecordedSound.NoTrack, recordedSoundFor(AudioStats.AUDIO_STATE_DISABLED))
        listOf(
            AudioStats.AUDIO_STATE_SOURCE_SILENCED,
            AudioStats.AUDIO_STATE_ENCODER_ERROR,
            AudioStats.AUDIO_STATE_SOURCE_ERROR,
        ).forEach { assertEquals(RecordedSound.Failed, recordedSoundFor(it)) }
    }

    @Test
    fun aFailureInARunningRecordingNeedsConfirmation() {
        val silenced = AudioStats.AUDIO_STATE_SOURCE_SILENCED
        val reports = SoundReports()
        assertEquals(RecordedSound.On, reports.next(AudioStats.AUDIO_STATE_ACTIVE))
        assertEquals(RecordedSound.Muted, reports.next(AudioStats.AUDIO_STATE_MUTED))
        assertEquals(RecordedSound.Muted, reports.next(silenced))
        assertEquals(RecordedSound.On, reports.next(AudioStats.AUDIO_STATE_ACTIVE))
        assertEquals(RecordedSound.On, reports.next(silenced))
        assertEquals(RecordedSound.Failed, reports.next(silenced))
        assertEquals(RecordedSound.On, reports.next(AudioStats.AUDIO_STATE_ACTIVE))
        assertEquals(RecordedSound.Failed, SoundReports().next(silenced))
    }
}
