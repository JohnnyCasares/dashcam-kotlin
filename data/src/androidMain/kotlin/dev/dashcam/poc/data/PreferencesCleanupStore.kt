package dev.dashcam.poc.data

import android.content.SharedPreferences
import dev.dashcam.poc.domain.CleanupStore
import dev.dashcam.poc.domain.SpaceNews
import kotlin.time.Instant

class PreferencesCleanupStore(private val preferences: SharedPreferences) : CleanupStore {

    override suspend fun lastAgeCheck(): Instant? =
        preferences.getString(LAST_AGE_CHECK, null)?.toLongOrNull()?.let(Instant::fromEpochMilliseconds)

    override suspend fun setLastAgeCheck(time: Instant) {
        preferences.edit().putString(LAST_AGE_CHECK, time.toEpochMilliseconds().toString()).apply()
    }

    override suspend fun spaceNews(): SpaceNews = when (preferences.getString(SPACE_NEWS, null)) {
        null -> SpaceNews.Undecided
        ANSWERED -> SpaceNews.Answered
        else -> SpaceNews.Unanswered
    }

    override suspend fun setSpaceNews(news: SpaceNews) {
        val stored = when (news) {
            SpaceNews.Undecided -> null
            SpaceNews.Unanswered -> UNANSWERED
            SpaceNews.Answered -> ANSWERED
        }
        preferences.edit().putString(SPACE_NEWS, stored).apply()
    }

    private companion object {
        const val LAST_AGE_CHECK = "last_age_check"
        const val SPACE_NEWS = "space_news"
        const val UNANSWERED = "unanswered"
        const val ANSWERED = "answered"
    }
}
