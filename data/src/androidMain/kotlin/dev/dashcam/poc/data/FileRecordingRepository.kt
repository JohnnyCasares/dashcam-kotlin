package dev.dashcam.poc.data

import dev.dashcam.poc.domain.LateCommit
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RecordingDraft
import dev.dashcam.poc.domain.RecordingRepository
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

class FileRecordingRepository(
    private val files: RecordingFiles,
    private val inspector: VideoInspector,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : RecordingRepository {

    private data class FileKey(val id: String, val sizeBytes: Long)

    private val _recordings = MutableStateFlow<List<Recording>?>(null)
    override val recordings: StateFlow<List<Recording>?> = _recordings.asStateFlow()

    private val _lateCommits = MutableStateFlow(emptyMap<String, LateCommit>())
    override val lateCommits: StateFlow<Map<String, LateCommit>> = _lateCommits.asStateFlow()

    private val durations = ConcurrentHashMap<FileKey, Long>()
    private val thumbnails: MutableMap<String, ByteArray> =
        Collections.synchronizedMap(LruMap(THUMBNAIL_CACHE_SIZE))
    private val thumbnailPermits = Semaphore(MAX_PARALLEL_THUMBNAILS)

    /** Guards file mutations, [draftsOfThisProcess] and publishing. */
    private val mutex = Mutex()
    private val draftsOfThisProcess = mutableSetOf<String>()

    override suspend fun refresh() = withContext(io) {
        // Reading many videos is slow, so it happens before taking the lock: a recording can
        // start meanwhile, and publishing then finds the durations in the cache.
        files.listFinished().forEach(::durationOf)
        mutex.withLock {
            recoverDrafts()
            publish()
        }
    }

    override suspend fun createDraft(): RecordingDraft = withContext(io) {
        mutex.withLock {
            val id = RecordingFiles.nameFor(now())
            files.pending(id)
            draftsOfThisProcess += id
            RecordingDraft(id)
        }
    }

    override suspend fun commit(draft: RecordingDraft): Recording? = withContext(io) {
        mutex.withLock {
            val recording = try {
                commitFile(files.pending(draft.id))
            } catch (e: IOException) {
                _lateCommits.update { it + (draft.id to LateCommit.Waiting) }
                throw e
            } finally {
                // After a failure too: from now on the draft is one to recover.
                draftsOfThisProcess -= draft.id
            }
            publishIfLoaded()
            recording
        }
    }

    override suspend fun discard(draft: RecordingDraft): Unit = withContext(io) {
        mutex.withLock {
            try {
                files.pending(draft.id).delete()
            } finally {
                draftsOfThisProcess -= draft.id
            }
        }
    }

    override suspend fun recoverInterrupted(): Int = withContext(io) {
        mutex.withLock {
            val recovered = recoverDrafts()
            publishIfLoaded()
            recovered
        }
    }

    override suspend fun delete(id: String): Boolean = withContext(io) {
        mutex.withLock {
            val deleted = try {
                val file = files.finished(id)
                file.delete() || !file.exists()
            } catch (_: IOException) {
                false
            }
            if (deleted) thumbnails -= id
            publishIfLoaded()
            deleted
        }
    }

    override suspend fun thumbnail(id: String): ByteArray? = withContext(io) {
        thumbnailPermits.withPermit {
            thumbnails[id] ?: try {
                inspector.thumbnail(files.finished(id))?.also { thumbnails[id] = it }
            } catch (_: IOException) {
                null
            }
        }
    }

    override suspend fun freeBytes(): Long = withContext(io) { files.freeBytes() }

    private suspend fun recoverDrafts(): Int {
        val recovered = files.listPending()
            .filter { it.name !in draftsOfThisProcess }
            .count { file ->
                try {
                    commitFile(file) != null
                } catch (_: IOException) {
                    // Stays pending, to be tried again.
                    false
                }
            }
        _lateCommits.update { commits ->
            commits.mapValues { (id, state) -> if (state == LateCommit.Waiting) lateCommitOf(id) else state }
        }
        return recovered
    }

    private fun lateCommitOf(id: String): LateCommit = when {
        files.pending(id).isFile -> LateCommit.Waiting
        files.finished(id).isFile -> LateCommit.Saved
        else -> LateCommit.Dropped
    }

    /** Only deletes a file that cannot contain footage; anything doubtful is kept. */
    private suspend fun commitFile(file: File): Recording? {
        if (file.length() < MIN_DAMAGED_SIZE && isUnreadable(file)) {
            file.delete()
            return null
        }
        val target = files.finished(file.name)
        if (!file.renameTo(target)) throw IOException("Cannot move $file to $target")
        return recordingOf(target)
    }

    /** Reading can also fail because the phone is busy, and that must not cost a short video. */
    private suspend fun isUnreadable(file: File): Boolean {
        if (file.length() == 0L) return true
        repeat(READ_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(READ_RETRY_DELAY)
            if (durationOf(file) != null) return false
        }
        return true
    }

    /** A failure here must not make a file operation that succeeded look failed. */
    private fun publishIfLoaded() {
        if (_recordings.value == null) return
        try {
            publish()
        } catch (_: IOException) {
            // The list is stale until the next refresh.
        }
    }

    private fun publish() {
        _recordings.value = files.listFinished()
            .map(::recordingOf)
            .sortedByDescending { it.createdAtEpochMs }
    }

    private fun recordingOf(file: File) = Recording(
        id = file.name,
        createdAtEpochMs = RecordingFiles.createdAtEpochMs(file),
        durationMs = durationOf(file),
        sizeBytes = file.length(),
    )

    /**
     * A readable file without any duration has no playable footage, so it counts as unreadable.
     * Only successes are cached, because a failure can be temporary.
     */
    private fun durationOf(file: File): Long? {
        val size = file.length()
        if (size == 0L) return null
        val key = FileKey(file.name, size)
        return durations[key]
            ?: inspector.durationMs(file)?.takeIf { it > 0 }?.also { durations[key] = it }
    }

    private class LruMap(private val maxEntries: Int) :
        LinkedHashMap<String, ByteArray>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, ByteArray>) = size > maxEntries
    }

    private companion object {
        /** An unreadable file below this size holds only headers, no footage. */
        const val MIN_DAMAGED_SIZE = 256 * 1024L
        const val READ_ATTEMPTS = 3
        val READ_RETRY_DELAY = 200.milliseconds
        const val MAX_PARALLEL_THUMBNAILS = 2
        const val THUMBNAIL_CACHE_SIZE = 60
    }
}
