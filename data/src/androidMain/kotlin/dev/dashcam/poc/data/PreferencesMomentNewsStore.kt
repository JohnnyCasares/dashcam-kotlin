package dev.dashcam.poc.data

import android.content.SharedPreferences
import dev.dashcam.poc.domain.MomentNewsStore
import dev.dashcam.poc.domain.OneFileNews

class PreferencesMomentNewsStore(private val preferences: SharedPreferences) : MomentNewsStore {

    override suspend fun oneFileNews(): OneFileNews = when (preferences.getString(ONE_FILE_NEWS, null)) {
        null -> OneFileNews.NotNeeded
        KNOWN -> OneFileNews.Known
        else -> OneFileNews.Due
    }

    override suspend fun setOneFileNews(news: OneFileNews) {
        val stored = when (news) {
            OneFileNews.NotNeeded -> null
            OneFileNews.Due -> DUE
            OneFileNews.Known -> KNOWN
        }
        preferences.edit().putString(ONE_FILE_NEWS, stored).apply()
    }

    private companion object {
        const val ONE_FILE_NEWS = "one_file_news"
        const val DUE = "due"
        const val KNOWN = "known"
    }
}
