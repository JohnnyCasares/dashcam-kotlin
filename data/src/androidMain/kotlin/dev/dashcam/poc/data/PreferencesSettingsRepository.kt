package dev.dashcam.poc.data

import android.content.SharedPreferences
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.domain.CoolChoice
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.PictureRate
import dev.dashcam.poc.domain.RetentionPeriod
import dev.dashcam.poc.domain.RetentionUnit
import dev.dashcam.poc.domain.SettingsRepository
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.WhenFull
import dev.dashcam.poc.domain.Zoom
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

    override suspend fun setZoom(zoom: Zoom) {
        val stored = when (zoom) {
            is Zoom.Ratio -> zoom.value.toString()
            Zoom.WideLens -> WIDE_LENS
        }
        preferences.edit().putString(ZOOM, stored).apply()
        _settings.value = _settings.value.copy(zoom = zoom)
    }

    override suspend fun setCameraMode(mode: CameraMode) {
        preferences.edit().putString(CAMERA_MODE, mode.key).apply()
        _settings.value = _settings.value.copy(cameraMode = mode)
    }

    override suspend fun setDualLayout(layout: DualLayout) {
        preferences.edit().putString(DUAL_LAYOUT, layout.key).apply()
        _settings.value = _settings.value.copy(dualLayout = layout)
    }

    override suspend fun setClipLength(length: ClipLength) {
        preferences.edit().putString(CLIP_LENGTH, length.key).apply()
        _settings.value = _settings.value.copy(clipLength = length)
    }

    override suspend fun setPictureRate(rate: PictureRate) {
        preferences.edit().putString(PICTURE_RATE, rate.key).apply()
        _settings.value = _settings.value.copy(pictureRate = rate)
    }

    override suspend fun setCoolChoice(choice: CoolChoice) {
        preferences.edit().putString(COOL_MODE, choice.key).apply()
        _settings.value = _settings.value.copy(coolChoice = choice)
    }

    override suspend fun setDarkensScreen(darkensScreen: Boolean) {
        preferences.edit().putBoolean(DARK_SCREEN, darkensScreen).apply()
        _settings.value = _settings.value.copy(darkensScreen = darkensScreen)
    }

    override suspend fun setDeleteAfter(period: RetentionPeriod?) {
        preferences.edit().putString(DELETE_AFTER, period?.let { "${it.count}${it.unit.key}" } ?: NEVER).apply()
        _settings.value = _settings.value.copy(deleteAfter = period)
    }

    override suspend fun setWhenFull(whenFull: WhenFull) {
        val stored = when (whenFull) {
            WhenFull.DeleteOldest -> DELETE_OLDEST
            WhenFull.StopRecording -> STOP_RECORDING
        }
        preferences.edit().putString(WHEN_FULL, stored).apply()
        _settings.value = _settings.value.copy(whenFull = whenFull)
    }

    override suspend fun setRecordSound(recordSound: Boolean) {
        preferences.edit().putBoolean(RECORD_SOUND, recordSound).apply()
        _settings.value = _settings.value.copy(recordSound = recordSound)
    }

    override suspend fun setLogTrips(logTrips: Boolean) {
        preferences.edit().putBoolean(LOG_TRIPS, logTrips).apply()
        _settings.value = _settings.value.copy(logTrips = logTrips)
    }

    override suspend fun setLogPhone(logPhone: Boolean) {
        preferences.edit().putBoolean(LOG_PHONE, logPhone).apply()
        _settings.value = _settings.value.copy(logPhone = logPhone)
    }

    override suspend fun setTestsImpacts(testsImpacts: Boolean) {
        preferences.edit().putBoolean(IMPACT_TEST, testsImpacts).apply()
        _settings.value = _settings.value.copy(testsImpacts = testsImpacts)
    }

    private fun read(): AppSettings {
        val defaults = AppSettings()
        val storedKey = preferences.getString(VIDEO_QUALITY, null)
        val storedMode = preferences.getString(CAMERA_MODE, null)
        val storedLayout = preferences.getString(DUAL_LAYOUT, null)
        val storedClipLength = preferences.getString(CLIP_LENGTH, null)
        val storedRate = preferences.getString(PICTURE_RATE, null)
        val storedCoolChoice = preferences.getString(COOL_MODE, null)
        return defaults.copy(
            videoQuality = VideoQuality.entries.find { it.key == storedKey } ?: defaults.videoQuality,
            zoom = preferences.getString(ZOOM, null)?.let(::parseZoom) ?: defaults.zoom,
            cameraMode = CameraMode.entries.find { it.key == storedMode } ?: defaults.cameraMode,
            dualLayout = DualLayout.entries.find { it.key == storedLayout } ?: defaults.dualLayout,
            clipLength = ClipLength.entries.find { it.key == storedClipLength } ?: defaults.clipLength,
            pictureRate = PictureRate.entries.find { it.key == storedRate } ?: defaults.pictureRate,
            coolChoice = CoolChoice.entries.find { it.key == storedCoolChoice } ?: defaults.coolChoice,
            darkensScreen = preferences.getBoolean(DARK_SCREEN, defaults.darkensScreen),
            deleteAfter = preferences.getString(DELETE_AFTER, null)?.let(::parsePeriod),
            whenFull = when (preferences.getString(WHEN_FULL, null)) {
                null -> defaults.whenFull
                DELETE_OLDEST -> WhenFull.DeleteOldest
                // An unreadable choice deletes nothing.
                else -> WhenFull.StopRecording
            },
            recordSound = preferences.getBoolean(RECORD_SOUND, defaults.recordSound),
            logTrips = preferences.getBoolean(LOG_TRIPS, defaults.logTrips),
            logPhone = preferences.getBoolean(LOG_PHONE, defaults.logPhone),
            testsImpacts = preferences.getBoolean(IMPACT_TEST, defaults.testsImpacts),
        )
    }

    /** Anything that is not exactly a period means never. */
    private fun parsePeriod(stored: String): RetentionPeriod? {
        val (count, key) = PERIOD.matchEntire(stored)?.destructured ?: return null
        val unit = RetentionUnit.entries.find { it.key == key.single() } ?: return null
        return RetentionPeriod(count.toInt(), unit)
    }

    private fun parseZoom(stored: String): Zoom? =
        if (stored == WIDE_LENS) {
            Zoom.WideLens
        } else {
            stored.toFloatOrNull()?.takeIf { it.isFinite() && it > 0 }?.let(Zoom::Ratio)
        }

    private companion object {
        const val VIDEO_QUALITY = "video_quality"
        const val ZOOM = "zoom"
        const val RECORD_SOUND = "record_sound"
        const val LOG_TRIPS = "log_trips"
        const val LOG_PHONE = "log_phone"
        const val IMPACT_TEST = "impact_test"
        const val CAMERA_MODE = "camera_mode"
        const val DUAL_LAYOUT = "dual_layout"
        const val CLIP_LENGTH = "clip_length"
        const val PICTURE_RATE = "picture_rate"
        const val COOL_MODE = "cool_mode"
        const val DARK_SCREEN = "dark_screen"
        const val WHEN_FULL = "when_full"
        const val DELETE_OLDEST = "delete_oldest"
        const val STOP_RECORDING = "stop"
        const val DELETE_AFTER = "delete_after"
        const val NEVER = "never"
        val PERIOD = Regex("([1-9][0-9]?)([a-z])")
        const val WIDE_LENS = "wide"
    }
}
