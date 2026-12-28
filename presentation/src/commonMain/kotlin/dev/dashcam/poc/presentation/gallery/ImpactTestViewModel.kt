package dev.dashcam.poc.presentation.gallery

import dev.dashcam.poc.domain.ImpactCounts
import dev.dashcam.poc.domain.ImpactFigures
import dev.dashcam.poc.domain.ImpactLogEvent
import dev.dashcam.poc.domain.ImpactLogs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

data class ImpactReaction(val timeMs: Long, val figures: ImpactFigures)

data class ImpactTestView(
    val reactions: List<ImpactReaction>,
    /** As of the last line, which can be up to ten minutes old while the trip is recorded. */
    val counts: ImpactCounts,
    /** The sensor could not be used, at least for a part of the trip. */
    val hasFailed: Boolean,
)

class ImpactTestViewModel(
    private val logs: ImpactLogs,
    background: CoroutineDispatcher = Dispatchers.Default,
) : LogViewModel<ImpactTestView>(background) {

    override suspend fun read(tripId: Long): ImpactTestView? {
        val rows = logs.read(tripId)?.takeIf { it.isNotEmpty() } ?: return null
        return ImpactTestView(
            reactions = rows.filter { it.event == ImpactLogEvent.Reaction }
                .mapNotNull { row -> row.figures?.let { ImpactReaction(row.timeMs, it) } },
            counts = rows.last().counts,
            hasFailed = rows.any { it.event == ImpactLogEvent.Failed },
        )
    }

    override suspend fun share(tripId: Long) = logs.share(tripId)

    override suspend fun delete(tripId: Long) = logs.delete(tripId)
}
