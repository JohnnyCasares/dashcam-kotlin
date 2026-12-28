package dev.dashcam.poc.data

import android.content.SharedPreferences
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.domain.CoolChoice
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.ImpactTotals
import dev.dashcam.poc.domain.OneFileNews
import dev.dashcam.poc.domain.PictureRate
import dev.dashcam.poc.domain.RetentionPeriod
import dev.dashcam.poc.domain.RetentionUnit
import dev.dashcam.poc.domain.SpaceNews
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.WhenFull
import dev.dashcam.poc.domain.Zoom
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class PreferencesSettingsRepositoryTest {
    private val preferences = InMemoryPreferences()

    @Test
    fun startsWithHighQuality() {
        assertEquals(VideoQuality.High, PreferencesSettingsRepository(preferences).settings.value.videoQuality)
    }

    @Test
    fun everyQualitySurvivesARestart() = runTest {
        VideoQuality.entries.forEach { quality ->
            val repository = PreferencesSettingsRepository(preferences)
            repository.setVideoQuality(quality)
            assertEquals(quality, repository.settings.value.videoQuality)
            assertEquals(quality, PreferencesSettingsRepository(preferences).settings.value.videoQuality)
        }
    }

    @Test
    fun soundIsOnUntilTurnedOffAndThatSurvivesARestart() = runTest {
        val repository = PreferencesSettingsRepository(preferences)
        assertTrue(repository.settings.value.recordSound)
        repository.setRecordSound(false)
        assertFalse(repository.settings.value.recordSound)
        assertFalse(PreferencesSettingsRepository(preferences).settings.value.recordSound)
    }

    @Test
    fun tripsAreLoggedOnlyOnRequestAndThatSurvivesARestart() = runTest {
        val repository = PreferencesSettingsRepository(preferences)
        assertFalse(repository.settings.value.logTrips)
        repository.setLogTrips(true)
        assertTrue(repository.settings.value.logTrips)
        assertTrue(PreferencesSettingsRepository(preferences).settings.value.logTrips)
        assertFalse(repository.settings.value.logPhone)
        repository.setLogPhone(true)
        assertTrue(repository.settings.value.logPhone)
        assertTrue(PreferencesSettingsRepository(preferences).settings.value.logPhone)
        assertFalse(repository.settings.value.testsImpacts)
        repository.setTestsImpacts(true)
        assertTrue(repository.settings.value.testsImpacts)
        assertTrue(PreferencesSettingsRepository(preferences).settings.value.testsImpacts)
    }

    @Test
    fun whatTheImpactTestHasCountedSurvivesARestart() {
        val totals = PreferencesImpactTotals(preferences)
        assertEquals(ImpactTotals(), totals.totals.value)
        totals.add(listenedMs = 600_000, reactions = 0)
        totals.add(listenedMs = 0, reactions = 1)
        assertEquals(ImpactTotals(600_000, 1), totals.totals.value)
        assertEquals(ImpactTotals(600_000, 1), PreferencesImpactTotals(preferences).totals.value)
        totals.clear()
        assertEquals(ImpactTotals(), PreferencesImpactTotals(preferences).totals.value)
    }

    @Test
    fun storedKeysNeverChange() {
        assertEquals(listOf("high", "standard", "space_saver"), VideoQuality.entries.map { it.key })
    }

    @Test
    fun unknownKeyFallsBackToTheDefault() {
        preferences.edit().putString("video_quality", "ultra").apply()
        assertEquals(VideoQuality.High, PreferencesSettingsRepository(preferences).settings.value.videoQuality)
    }

    @Test
    fun zoomSurvivesARestartAndLeavesTheQualityAlone() = runTest {
        PreferencesSettingsRepository(preferences).setVideoQuality(VideoQuality.Standard)
        listOf(Zoom.Ratio(0.6f), Zoom.Ratio(2.4f), Zoom.WideLens).forEach { zoom ->
            val repository = PreferencesSettingsRepository(preferences)
            repository.setZoom(zoom)
            assertEquals(zoom, repository.settings.value.zoom)
            assertEquals(
                AppSettings(VideoQuality.Standard, zoom),
                PreferencesSettingsRepository(preferences).settings.value,
            )
        }
    }

    @Test
    fun missingOrBadZoomFallsBackToNone() {
        assertEquals(Zoom.Ratio(1f), PreferencesSettingsRepository(preferences).settings.value.zoom)
        listOf("", "tele", "NaN", "Infinity", "0", "-2").forEach { stored ->
            preferences.edit().putString("zoom", stored).apply()
            assertEquals(Zoom.Ratio(1f), PreferencesSettingsRepository(preferences).settings.value.zoom, stored)
        }
    }

    @Test
    fun cameraModeAndLayoutSurviveARestart() = runTest {
        assertEquals(AppSettings(), PreferencesSettingsRepository(preferences).settings.value)
        for (mode in CameraMode.entries) for (layout in DualLayout.entries) {
            PreferencesSettingsRepository(preferences).apply {
                setCameraMode(mode)
                setDualLayout(layout)
            }
            val restarted = PreferencesSettingsRepository(preferences).settings.value
            assertEquals(AppSettings(cameraMode = mode, dualLayout = layout), restarted)
        }
    }

    @Test
    fun clipLengthSurvivesARestart() = runTest {
        assertEquals(ClipLength.ThreeMinutes, PreferencesSettingsRepository(preferences).settings.value.clipLength)
        ClipLength.entries.forEach { length ->
            PreferencesSettingsRepository(preferences).setClipLength(length)
            assertEquals(AppSettings(clipLength = length), PreferencesSettingsRepository(preferences).settings.value)
        }
        assertEquals(listOf("1m", "3m", "5m", "10m", "off"), ClipLength.entries.map { it.key })
        preferences.edit().putString("clip_length", "2m").apply()
        assertEquals(AppSettings(), PreferencesSettingsRepository(preferences).settings.value)
    }

    @Test
    fun coolChoiceSurvivesARestart() = runTest {
        assertEquals(CoolChoice.Automatic, PreferencesSettingsRepository(preferences).settings.value.coolChoice)
        CoolChoice.entries.forEach { choice ->
            PreferencesSettingsRepository(preferences).setCoolChoice(choice)
            assertEquals(AppSettings(coolChoice = choice), PreferencesSettingsRepository(preferences).settings.value)
        }
        assertEquals(listOf("automatic", "off"), CoolChoice.entries.map { it.key }, "Stored keys never change")
    }

    @Test
    fun darkScreenIsOffUntilChosenAndSurvivesARestart() = runTest {
        assertFalse(PreferencesSettingsRepository(preferences).settings.value.darkensScreen)
        PreferencesSettingsRepository(preferences).setDarkensScreen(true)
        assertEquals(AppSettings(darkensScreen = true), PreferencesSettingsRepository(preferences).settings.value)
    }

    @Test
    fun pictureRateSurvivesARestart() = runTest {
        assertEquals(PictureRate.Normal, PreferencesSettingsRepository(preferences).settings.value.pictureRate)
        for (rate in listOf(PictureRate.Low, PictureRate.Normal)) {
            PreferencesSettingsRepository(preferences).setPictureRate(rate)
            assertEquals(AppSettings(pictureRate = rate), PreferencesSettingsRepository(preferences).settings.value)
        }
        assertEquals(listOf("normal", "low"), PictureRate.entries.map { it.key })
        preferences.edit().putString("picture_rate", "15").apply()
        assertEquals(AppSettings(), PreferencesSettingsRepository(preferences).settings.value)
    }

    @Test
    fun retentionPeriodSurvivesARestart() = runTest {
        for (unit in RetentionUnit.entries) for (count in listOf(1, 14, 99)) {
            val period = RetentionPeriod(count, unit)
            PreferencesSettingsRepository(preferences).setDeleteAfter(period)
            assertEquals(AppSettings(deleteAfter = period), PreferencesSettingsRepository(preferences).settings.value)
        }
        PreferencesSettingsRepository(preferences).setDeleteAfter(null)
        assertEquals(AppSettings(), PreferencesSettingsRepository(preferences).settings.value)
        assertEquals(listOf('d', 'w', 'm', 'y'), RetentionUnit.entries.map { it.key })
    }

    @Test
    fun anUnreadablePeriodMeansNever() {
        listOf("", "never", "w", "2", "0d", "00d", "100d", "-1d", "2x", "2D", " 2d", "2d ", "2w3", "1.5d").forEach { stored ->
            preferences.edit().putString("delete_after", stored).apply()
            assertNull(PreferencesSettingsRepository(preferences).settings.value.deleteAfter, stored)
        }
        preferences.edit().putString("delete_after", "2w").apply()
        val twoWeeks = RetentionPeriod(2, RetentionUnit.Weeks)
        assertEquals(twoWeeks, PreferencesSettingsRepository(preferences).settings.value.deleteAfter)
    }

    @Test
    fun whenFullSurvivesARestartAndDamageDeletesNothing() = runTest {
        fun stored() = PreferencesSettingsRepository(preferences).settings.value.whenFull
        assertEquals(WhenFull.DeleteOldest, stored())
        WhenFull.entries.reversed().forEach {
            PreferencesSettingsRepository(preferences).setWhenFull(it)
            assertEquals(it, stored())
        }
        preferences.edit().putString("when_full", "Delete_oldest").apply()
        assertEquals(WhenFull.StopRecording, stored())
    }

    @Test
    fun spaceNewsSurvivesARestartAndDamageMeansUnanswered() = runTest {
        assertEquals(SpaceNews.Undecided, PreferencesCleanupStore(preferences).spaceNews())
        SpaceNews.entries.forEach {
            PreferencesCleanupStore(preferences).setSpaceNews(it)
            assertEquals(it, PreferencesCleanupStore(preferences).spaceNews())
        }
        preferences.edit().putString("space_news", "yes").apply()
        assertEquals(SpaceNews.Unanswered, PreferencesCleanupStore(preferences).spaceNews())
    }

    @Test
    fun whetherTheUserKnowsThatHalfIsKeptSurvivesARestart() = runTest {
        assertFalse(PreferencesCleanupStore(preferences).knowsHalfIsKept())
        for (knows in listOf(true, false)) {
            PreferencesCleanupStore(preferences).setKnowsHalfIsKept(knows)
            assertEquals(knows, PreferencesCleanupStore(preferences).knowsHalfIsKept())
        }
    }

    @Test
    fun oneFileNewsSurvivesARestartAndDamageMeansThatItIsTold() = runTest {
        assertEquals(OneFileNews.NotNeeded, PreferencesMomentNewsStore(preferences).oneFileNews())
        OneFileNews.entries.forEach {
            PreferencesMomentNewsStore(preferences).setOneFileNews(it)
            assertEquals(it, PreferencesMomentNewsStore(preferences).oneFileNews())
        }
        preferences.edit().putString("one_file_news", "yes").apply()
        assertEquals(OneFileNews.Due, PreferencesMomentNewsStore(preferences).oneFileNews())
    }

    @Test
    fun lastAgeCheckSurvivesARestartAndDamageMeansUnknown() = runTest {
        assertNull(PreferencesCleanupStore(preferences).lastAgeCheck())
        val time = Instant.fromEpochMilliseconds(1_798_000_000_123)
        PreferencesCleanupStore(preferences).setLastAgeCheck(time)
        assertEquals(time, PreferencesCleanupStore(preferences).lastAgeCheck())
        preferences.edit().putString("last_age_check", "yesterday").apply()
        assertNull(PreferencesCleanupStore(preferences).lastAgeCheck())
    }

    @Test
    fun cameraDefaultsAndStoredKeysNeverChangeByAccident() {
        assertEquals(CameraMode.RearOnly, AppSettings().cameraMode)
        assertEquals(listOf("rear", "front_and_rear"), CameraMode.entries.map { it.key })
        assertEquals(listOf("inset", "split"), DualLayout.entries.map { it.key })
        preferences.edit().putString("camera_mode", "side").putString("dual_layout", "round").apply()
        assertEquals(AppSettings(), PreferencesSettingsRepository(preferences).settings.value)
    }
}

/** Only what the stores use is supported. */
internal class InMemoryPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
    override fun contains(key: String) = key in values
    override fun getAll(): Map<String, *> = values.toMap()
    override fun edit(): SharedPreferences.Editor = Editor()

    override fun getStringSet(key: String, defValues: Set<String>?) = unsupported()
    override fun getInt(key: String, defValue: Int) = values[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long) = values[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float) = unsupported()
    override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) = unsupported()
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) = unsupported()

    private inner class Editor : SharedPreferences.Editor {
        private val changes = mutableMapOf<String, Any?>()

        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun apply() = values.putAll(changes)
        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun putStringSet(key: String, values: Set<String>?) = unsupported()
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = unsupported()
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun remove(key: String) = unsupported()
        override fun clear() = unsupported()
    }

    private fun unsupported(): Nothing = throw UnsupportedOperationException()
}
