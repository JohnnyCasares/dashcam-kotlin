package dev.dashcam.poc.data

import androidx.camera.core.CameraState
import androidx.camera.video.AudioStats
import androidx.camera.video.VideoRecordEvent
import androidx.lifecycle.Observer
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.RecordedSound
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.ZoomCapabilities
import kotlin.math.atan

/** Turns the camera states of one opening into events. */
internal class CameraStateObserver(
    private val zoom: ZoomCapabilities,
    private val emit: (RecorderEvent) -> Unit,
) : Observer<CameraState> {
    /**
     * The value delivered while subscribing always describes the previous opening, because the
     * current one can only report through the main thread later.
     */
    var isSubscribing = true
    var isReady = false
        private set

    override fun onChanged(value: CameraState) {
        if (isSubscribing) return
        val problem = value.error?.let { problemFor(it.code) }
        if (problem != null) {
            emit(RecorderEvent.CameraFailed(problem))
        } else if (value.type == CameraState.Type.OPEN && !isReady) {
            isReady = true
            emit(RecorderEvent.CameraReady(zoom))
        }
    }
}

internal data class LensGeometry(val sensorWidthMm: Float, val focalLengthMm: Float) {
    /** The view across the long side of the sensor. */
    val viewAngleDegrees: Double
        get() = Math.toDegrees(2 * atan(sensorWidthMm / (2.0 * focalLengthMm)))
}

/**
 * The widest of [lenses], or null if none is really wide.
 *
 * The angle alone is not enough. Phones can report a wrong sensor size, which makes the main lens
 * look wide, and can list it again under other ids, some of which crash the camera service. Those
 * have its focal length, while a wide lens always has a shorter one.
 */
internal fun <T : Any> findWideLens(main: LensGeometry, lenses: List<T>, geometryOf: (T) -> LensGeometry?): T? =
    lenses
        .mapNotNull { lens -> geometryOf(lens)?.let { geometry -> lens to geometry } }
        .filter { (_, geometry) -> geometry.focalLengthMm < main.focalLengthMm }
        .filter { (_, geometry) -> geometry.viewAngleDegrees >= SMALLEST_WIDE_ANGLE }
        .maxByOrNull { (_, geometry) -> geometry.viewAngleDegrees }
        ?.first

/** Normal phone lenses see about 65 to 80 degrees. */
private const val SMALLEST_WIDE_ANGLE = 85.0

/**
 * The one of [ranges], in pictures per second, that makes the camera work less without making the video useless.
 * Only the end of a range counts: in daylight the camera goes as high as it may.
 */
internal fun lowRateOf(ranges: Collection<IntRange>): IntRange? =
    ranges.find { it.first == LOWEST_USEFUL_RATE && it.last == LOWEST_USEFUL_RATE }
        ?: ranges.filter { it.last in LOWEST_USEFUL_RATE..HIGHEST_LOW_RATE }.maxWithOrNull(compareBy({ it.last }, { it.first }))

/**
 * The same for several cameras that record together, each with its own ranges. A camera that has not got the range
 * takes another one without saying so, and then the cameras would differ.
 */
internal fun commonLowRateOf(rangesOfEach: List<Collection<IntRange>>): IntRange? =
    rangesOfEach.map { it.toSet() }.reduceOrNull(Set<IntRange>::intersect)?.let(::lowRateOf)

private const val LOWEST_USEFUL_RATE = 15
private const val HIGHEST_LOW_RATE = 24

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

/** Turns the audio states of one recording into what is reported. */
internal class SoundReports {
    private var last: RecordedSound? = null
    private var reported = RecordedSound.NoTrack

    /**
     * Right after sound is turned on again, CameraX says for a moment that the microphone is
     * silenced. So a running recording only counts as failed the second time it says so.
     */
    fun next(audioState: Int): RecordedSound {
        val current = recordedSoundFor(audioState)
        val isUnconfirmed = current == RecordedSound.Failed && last != null && last != RecordedSound.Failed
        last = current
        if (!isUnconfirmed) reported = current
        return reported
    }
}

internal fun recordedSoundFor(audioState: Int): RecordedSound = when (audioState) {
    AudioStats.AUDIO_STATE_ACTIVE -> RecordedSound.On
    AudioStats.AUDIO_STATE_MUTED -> RecordedSound.Muted
    AudioStats.AUDIO_STATE_DISABLED -> RecordedSound.NoTrack
    else -> RecordedSound.Failed
}
