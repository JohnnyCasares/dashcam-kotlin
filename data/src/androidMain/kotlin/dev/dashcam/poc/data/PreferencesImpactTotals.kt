package dev.dashcam.poc.data

import android.content.SharedPreferences
import dev.dashcam.poc.domain.ImpactTotals
import dev.dashcam.poc.domain.ImpactTotalsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PreferencesImpactTotals(private val preferences: SharedPreferences) : ImpactTotalsStore {
    private val _totals = MutableStateFlow(
        ImpactTotals(preferences.getLong(LISTENED_MS, 0), preferences.getInt(REACTIONS, 0)),
    )
    override val totals: StateFlow<ImpactTotals> = _totals.asStateFlow()

    @Synchronized
    override fun add(listenedMs: Long, reactions: Int) {
        val before = _totals.value
        store(ImpactTotals(before.listenedMs + listenedMs, before.reactions + reactions))
    }

    @Synchronized
    override fun clear() = store(ImpactTotals())

    private fun store(totals: ImpactTotals) {
        preferences.edit().putLong(LISTENED_MS, totals.listenedMs).putInt(REACTIONS, totals.reactions).apply()
        _totals.value = totals
    }

    private companion object {
        const val LISTENED_MS = "impact_test_listened_ms"
        const val REACTIONS = "impact_test_reactions"
    }
}
