package dev.dashcam.poc.domain

/** Everything recorded between pressing record and stopping. */
data class Trip(
    val id: Long,
    /** Oldest first, never empty. */
    val clips: List<Recording>,
) {
    val startedAtEpochMs: Long get() = clips.first().createdAtEpochMs
    val sizeBytes: Long get() = clips.sumOf { it.sizeBytes }

    /** The first clip that can be read, if there is one. */
    val cover: Recording get() = clips.firstOrNull { it.durationMs != null } ?: clips.first()

    /** Of the clips that can be read; null if none can. */
    val durationMs: Long? get() = clips.mapNotNull { it.durationMs }.takeIf { it.isNotEmpty() }?.sum()
}

/** Newest first. */
fun tripsOf(clips: List<Recording>): List<Trip> = clips
    .groupBy { it.tripId }
    .map { (id, tripClips) -> Trip(id, tripClips.sortedBy { it.createdAtEpochMs }) }
    .sortedByDescending { it.startedAtEpochMs }
