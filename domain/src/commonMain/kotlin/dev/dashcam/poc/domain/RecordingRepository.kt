package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.StateFlow

/** What became of a draft whose [RecordingRepository.commit] failed. */
enum class LateCommit { Waiting, Saved, Dropped }

interface RecordingRepository {
    /** Newest first; null until the first [refresh] completes. */
    val recordings: StateFlow<List<Recording>?>

    /** By draft id; only drafts of this process whose [commit] failed. */
    val lateCommits: StateFlow<Map<String, LateCommit>>

    /**
     * Also tries again to save drafts whose [commit] failed. Throws if storage is unavailable.
     */
    suspend fun refresh()

    /** Of all videos, also of those not finished or saved yet. Throws if storage is unavailable. */
    suspend fun tripIds(): Set<Long>

    /** Throws if storage is unavailable. */
    suspend fun createDraft(tripId: Long? = null): RecordingDraft

    /**
     * Moves a finished draft into the gallery. Returns null if it held nothing worth keeping.
     * Throws if it could not be moved; the draft is then kept for the next [refresh] or
     * [recoverInterrupted].
     */
    suspend fun commit(draft: RecordingDraft): Recording?

    suspend fun discard(draft: RecordingDraft)

    /**
     * Commits drafts left behind by a process that died or by a failed [commit], never one that is
     * still being recorded. Returns how many were saved.
     * Throws if storage is unavailable.
     */
    suspend fun recoverInterrupted(): Int

    /** Also deletes a kept video. */
    suspend fun delete(id: String): Boolean

    /** For automatic deletion: false, without touching it, if the video is kept, needed for a moment or gone. */
    suspend fun deleteUnlessKept(id: String): Boolean

    /** Protects a video from automatic deletion, or stops doing so, also for the moments that need it. */
    suspend fun setKept(id: String, kept: Boolean): Boolean

    /**
     * Keeps every finished video that a saved moment needs. One that is finished later is kept when it is saved.
     * False if that was not possible for all.
     */
    suspend fun keepMoments(): Boolean

    /** A JPEG image, or null if none can be produced. */
    suspend fun thumbnail(id: String): ByteArray?

    /** Throws if storage is unavailable. */
    suspend fun freeBytes(): Long
}
