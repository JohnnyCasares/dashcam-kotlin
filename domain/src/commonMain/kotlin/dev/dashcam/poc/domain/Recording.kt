package dev.dashcam.poc.domain

/** A finished video: one clip of a trip. */
data class Recording(
    /** Opaque outside the data layer. */
    val id: String,
    /** Shared by everything recorded between pressing record and stopping. */
    val tripId: Long,
    val createdAtEpochMs: Long,
    /** False for files this app did not name; [createdAtEpochMs] is then only a guess. */
    val isDateKnown: Boolean,
    /** Null when the file cannot be read; it is still listed and can be deleted. */
    val durationMs: Long?,
    val sizeBytes: Long,
    /** Never deleted automatically. */
    val isKept: Boolean,
)

/** A video that is being written and is not part of the gallery yet. */
data class RecordingDraft(
    val id: String,
    val tripId: Long,
    /** Where its footage begins, in the time of the trip. */
    val startMs: Long = tripId,
)
