package dev.dashcam.poc.domain

/** A finished video. */
data class Recording(
    /** Opaque outside the data layer. */
    val id: String,
    val createdAtEpochMs: Long,
    /** Null when the file cannot be read; it is still listed and can be deleted. */
    val durationMs: Long?,
    val sizeBytes: Long,
)

/** A video that is being written and is not part of the gallery yet. */
data class RecordingDraft(val id: String)
