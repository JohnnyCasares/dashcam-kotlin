package dev.dashcam.poc.presentation.gallery

import dev.dashcam.poc.domain.LogPoint
import dev.dashcam.poc.domain.PhoneLogSummary
import dev.dashcam.poc.domain.PhoneLogs
import dev.dashcam.poc.domain.batteryLevels
import dev.dashcam.poc.domain.summary
import dev.dashcam.poc.domain.temperatures
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

data class PhoneLogView(
    val summary: PhoneLogSummary,
    val temperatures: List<LogPoint>,
    val batteryLevels: List<LogPoint>,
)

class PhoneLogViewModel(
    private val logs: PhoneLogs,
    background: CoroutineDispatcher = Dispatchers.Default,
) : LogViewModel<PhoneLogView>(background) {

    override suspend fun read(tripId: Long): PhoneLogView? =
        logs.read(tripId)?.let { rows -> rows.summary()?.let { PhoneLogView(it, rows.temperatures(), rows.batteryLevels()) } }

    override suspend fun share(tripId: Long) = logs.share(tripId)

    override suspend fun delete(tripId: Long) = logs.delete(tripId)
}
