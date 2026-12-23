package dev.dashcam.poc.data

import android.content.SharedPreferences
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.SettingsRepository
import dev.dashcam.poc.domain.VideoQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Reads synchronously on creation, so that the first camera opening has the right quality. */
class PreferencesSettingsRepository(private val preferences: SharedPreferences) : SettingsRepository {

    private val _settings = MutableStateFlow(read())
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    override suspend fun setVideoQuality(quality: VideoQuality) {
        preferences.edit().putString(VIDEO_QUALITY, quality.key).apply()
        _settings.value = _settings.value.copy(videoQuality = quality)
    }

    private fun read(): AppSettings {
        val defaults = AppSettings()
        val storedKey = preferences.getString(VIDEO_QUALITY, null)
        return defaults.copy(
            videoQuality = VideoQuality.entries.find { it.key == storedKey } ?: defaults.videoQuality,
        )
    }

    private companion object {
        const val VIDEO_QUALITY = "video_quality"
    }
}
