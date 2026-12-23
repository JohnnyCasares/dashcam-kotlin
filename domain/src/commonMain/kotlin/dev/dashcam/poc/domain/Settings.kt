package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.StateFlow

/** [key] is what gets stored; it must never change. */
enum class VideoQuality(val key: String, val videoBitsPerSecond: Int) {
    High("high", 10_000_000),
    Standard("standard", 5_000_000),
    SpaceSaver("space_saver", 2_000_000),
    ;

    /** An estimate that includes sound. */
    val bytesPerHour: Long
        get() = (videoBitsPerSecond + AUDIO_BITS_PER_SECOND) * SECONDS_PER_HOUR / BITS_PER_BYTE

    private companion object {
        const val AUDIO_BITS_PER_SECOND = 128_000L
        const val SECONDS_PER_HOUR = 3_600
        const val BITS_PER_BYTE = 8
    }
}

data class AppSettings(
    val videoQuality: VideoQuality = VideoQuality.High,
    val zoom: Zoom = Zoom.Ratio(1f),
)

interface SettingsRepository {
    /** Holds the stored settings from the first read. */
    val settings: StateFlow<AppSettings>

    suspend fun setVideoQuality(quality: VideoQuality)

    suspend fun setZoom(zoom: Zoom)
}

interface CameraCapabilities {
    /** Qualities the camera records at their own resolution, without falling back to another. */
    suspend fun supportedQualities(): Set<VideoQuality>
}
