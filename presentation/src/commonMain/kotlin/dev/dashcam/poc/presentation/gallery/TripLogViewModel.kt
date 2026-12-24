package dev.dashcam.poc.presentation.gallery

import dev.dashcam.poc.domain.RoutePoint
import dev.dashcam.poc.domain.TripLogs
import dev.dashcam.poc.domain.TripSummary
import dev.dashcam.poc.domain.route
import dev.dashcam.poc.domain.summary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

data class TripLogView(val summary: TripSummary, val route: List<List<RoutePoint>>)

class TripLogViewModel(
    private val logs: TripLogs,
    background: CoroutineDispatcher = Dispatchers.Default,
) : LogViewModel<TripLogView>(background) {

    override suspend fun read(tripId: Long): TripLogView? =
        logs.read(tripId)?.let { track -> track.summary()?.let { TripLogView(it, track.route()) } }

    override suspend fun share(tripId: Long): Boolean {
        val track = logs.read(tripId)?.takeIf { it.segments.isNotEmpty() } ?: return false
        logs.share(track)
        return true
    }

    override suspend fun delete(tripId: Long) = logs.delete(tripId)
}
