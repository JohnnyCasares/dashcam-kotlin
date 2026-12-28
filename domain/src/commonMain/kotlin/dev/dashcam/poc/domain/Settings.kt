package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** [key] is what gets stored; it must never change. */
enum class VideoQuality(val key: String, val videoBitsPerSecond: Int) {
    High("high", 10_000_000),
    Standard("standard", 5_000_000),
    SpaceSaver("space_saver", 2_000_000),
    ;

    /** An estimate that includes sound. */
    val bytesPerHour: Long
        get() = (videoBitsPerSecond + AUDIO_BITS_PER_SECOND) * SECONDS_PER_HOUR / BITS_PER_BYTE

    fun bytesFor(duration: Duration): Long = (duration / 1.hours * bytesPerHour).toLong()

    private companion object {
        const val AUDIO_BITS_PER_SECOND = 128_000L
        const val SECONDS_PER_HOUR = 3_600
        const val BITS_PER_BYTE = 8
    }
}

/** What is recorded where only [supported] are possible: the next lower quality, or else the next higher. */
fun VideoQuality.closestIn(supported: Set<VideoQuality>): VideoQuality? {
    val fromHighest = VideoQuality.entries
    return fromHighest.drop(ordinal).firstOrNull { it in supported }
        ?: fromHighest.take(ordinal).lastOrNull { it in supported }
}

/** How long a recording runs before it goes on in another file. [key] is what gets stored; it must never change. */
enum class ClipLength(val key: String, /** Null: never. */ val duration: Duration?) {
    OneMinute("1m", 1.minutes),
    ThreeMinutes("3m", 3.minutes),
    FiveMinutes("5m", 5.minutes),
    TenMinutes("10m", 10.minutes),
    DoNotSplit("off", null),
}

/** How many pictures per second are recorded. [key] is what gets stored; it must never change. */
enum class PictureRate(val key: String) {
    /** The camera decides, which means 30 in daylight. */
    Normal("normal"),

    /** Fewer, so that the phone has less to do and stays cooler. See [CameraCapabilities.lowPictureRate]. */
    Low("low"),
}

/** Whether Colmena does something by itself when the phone gets hot. [key] is what gets stored; it must never change. */
enum class CoolChoice(val key: String) { Automatic("automatic"), Off("off") }

/** What happens to a recording when storage runs low. */
enum class WhenFull { DeleteOldest, StopRecording }

data class AppSettings(
    val videoQuality: VideoQuality = VideoQuality.High,
    val zoom: Zoom = Zoom.Ratio(1f),
    val cameraMode: CameraMode = CameraMode.RearOnly,
    /** Kept while only the rear camera is used. */
    val dualLayout: DualLayout = DualLayout.Inset,
    val clipLength: ClipLength = ClipLength.ThreeMinutes,
    val pictureRate: PictureRate = PictureRate.Normal,
    val coolChoice: CoolChoice = CoolChoice.Automatic,
    /** While recording, the record page goes dark some time after the last touch. */
    val darkensScreen: Boolean = false,
    /** Null: old videos are never deleted. */
    val deleteAfter: RetentionPeriod? = null,
    val whenFull: WhenFull = WhenFull.DeleteOldest,
    val recordSound: Boolean = true,
    /** Where a trip went is private, so the user has to ask for it. */
    val logTrips: Boolean = false,
    /** Battery, heat and gaps between clips, for trying the app out. */
    val logPhone: Boolean = false,
    /** Notes what the app would take for an impact, and does nothing else. */
    val testsImpacts: Boolean = false,
)

interface SettingsRepository {
    /** Holds the stored settings from the first read. */
    val settings: StateFlow<AppSettings>

    suspend fun setVideoQuality(quality: VideoQuality)

    suspend fun setZoom(zoom: Zoom)

    suspend fun setCameraMode(mode: CameraMode)

    suspend fun setDualLayout(layout: DualLayout)

    suspend fun setClipLength(length: ClipLength)

    suspend fun setPictureRate(rate: PictureRate)

    suspend fun setCoolChoice(choice: CoolChoice)

    suspend fun setDarkensScreen(darkensScreen: Boolean)

    suspend fun setDeleteAfter(period: RetentionPeriod?)

    suspend fun setWhenFull(whenFull: WhenFull)

    suspend fun setRecordSound(recordSound: Boolean)

    suspend fun setLogTrips(logTrips: Boolean)

    suspend fun setLogPhone(logPhone: Boolean)

    suspend fun setTestsImpacts(testsImpacts: Boolean)
}

interface CameraCapabilities {
    /** Qualities [mode] records at their own resolution, without falling back to another. */
    suspend fun supportedQualities(mode: CameraMode): Set<VideoQuality>

    /** Whether the phone can use a front and a rear camera at the same time. */
    suspend fun supportsFrontAndRear(): Boolean

    /**
     * What [PictureRate.Low] means with the lens that [zoom] uses, or with both cameras what each of them can do.
     * Null if there is no such rate, and then [mode] always records as with [PictureRate.Normal].
     */
    suspend fun lowPictureRate(mode: CameraMode, zoom: Zoom): LowPictureRate?

    /** Forgets every [RateObstacle]. A recording that is running goes on as it is. */
    fun retryLowPictureRate()
}

data class LowPictureRate(
    val perSecond: Int,
    /** Why the camera records as with [PictureRate.Normal] all the same. */
    val obstacle: RateObstacle? = null,
)

enum class RateObstacle {
    /** The camera took too long to open with it, which can be chance. It is tried again when the camera opens next. */
    SlowStart,

    /** The camera did not work with it. */
    DoesNotWork,
}
