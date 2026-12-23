package dev.dashcam.poc.data

import android.content.SharedPreferences
import dev.dashcam.poc.domain.CleanupStore
import kotlin.time.Instant

class PreferencesCleanupStore(private val preferences: SharedPreferences) : CleanupStore {

    override suspend fun lastAgeCheck(): Instant? =
        preferences.getString(LAST_AGE_CHECK, null)?.toLongOrNull()?.let(Instant::fromEpochMilliseconds)

    override suspend fun setLastAgeCheck(time: Instant) {
        preferences.edit().putString(LAST_AGE_CHECK, time.toEpochMilliseconds().toString()).apply()
    }

    private companion object {
        const val LAST_AGE_CHECK = "last_age_check"
    }
}
