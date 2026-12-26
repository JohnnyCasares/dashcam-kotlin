package dev.dashcam.poc.data

import dev.dashcam.poc.domain.LateCommit
import dev.dashcam.poc.domain.Moments
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RecordingDraft
import dev.dashcam.poc.domain.RecordingRepository
import java.io.File
import java.io.IOException
import java.util.Collections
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
    private val durations: DurationCache,
    private val moments: Moments,
    private val clock: TripClock = TripClock(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : RecordingRepository {

    private val _recordings = MutableStateFlow<List<Recording>?>(null)
    override val recordings: StateFlow<List<Recording>?> = _recordings.asStateFlow()

    private val _lateCommits = MutableStateFlow(emptyMap<String, LateCommit>())
    override val lateCommits: StateFlow<Map<String, LateCommit>> = _lateCommits.asStateFlow()

    private var isDurationCacheLoaded = false
    private val thumbnails: MutableMap<String, ByteArray> =
        Collections.synchronizedMap(LruMap(THUMBNAIL_CACHE_SIZE))
    private val thumbnailPermits = Semaphore(MAX_PARALLEL_THUMBNAILS)

    /** Guards file mutations and publishing. */
    private val mutex = Mutex()

    override suspend fun refresh() = withContext(io) {
        moments.load()
        // Reading many videos is slow, so it happens before taking the lock: a recording can
        // start meanwhile, and publishing then finds the durations in the cache.
        if (!isDurationCacheLoaded) durations.load()
        isDurationCacheLoaded = true
        files.listFinished().forEach(::durationOf)
        mutex.withLock {
            recoverDrafts()
            keepNeeded()
            publish()
            durations.save(files.listFinished().mapTo(mutableSetOf()) { it.name })
        }
    }

    override suspend fun tripIds(): Set<Long> = withContext(io) {
        mutex.withLock { clipNames().mapTo(mutableSetOf()) { it.tripStartEpochMs } }
    }

    override suspend fun createDraft(tripId: Long?): RecordingDraft = withContext(io) {
        mutex.withLock {
            val startEpochMs = unusedStart(from = tripId?.let(clock::nowIn) ?: clock.now())
            val name = ClipName(startEpochMs, tripStartEpochMs = tripId ?: startEpochMs)
            val id = name.toFileName()
            files.openDrafts += id
            if (tripId == null) clock.start(startEpochMs)
            RecordingDraft(id, name.tripStartEpochMs, startEpochMs)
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
                files.openDrafts -= draft.id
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
                files.openDrafts -= draft.id
            }
        }
    }

    override suspend fun recoverInterrupted(): Int = withContext(io) {
        moments.load()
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

    override suspend fun deleteUnlessKept(id: String): Boolean = withContext(io) {
        moments.load()
        mutex.withLock {
            val deleted = try {
                val file = files.unkept(id)
                !files.kept(id).exists() && file.isFile && !moments.mayNeed(recordingOf(file)) && file.delete()
            } catch (_: IOException) {
                false
            }
            if (deleted) {
                thumbnails -= id
                publishIfLoaded()
            }
            deleted
        }
    }

    override suspend fun setKept(id: String, kept: Boolean): Boolean = withContext(io) {
        mutex.withLock {
            val moved = try {
                val target = if (kept) files.kept(id) else files.unkept(id)
                val source = if (kept) files.unkept(id) else files.kept(id)
                if (!kept) moments.free(recordingOf(source))
                // A rename would silently replace a file that is already there.
                if (target.exists()) !source.exists() else source.renameTo(target)
            } catch (_: IOException) {
                false
            }
            publishIfLoaded()
            moved
        }
    }

    override suspend fun keepMoments(): Boolean = withContext(io) {
        mutex.withLock { keepNeeded().also { publishIfLoaded() } }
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
            // Read after listing, because new names are added while this runs.
            .filter { it.name !in files.openDrafts }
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
        val recording = recordingOf(file)
        // Straight to the kept ones, so that it never lies where it could be deleted.
        val isKept = moments.claim(recording)
        val target = if (isKept) files.kept(file.name) else files.unkept(file.name)
        if (!file.renameTo(target)) throw IOException("Cannot move $file to $target")
        return recording.copy(isKept = isKept)
    }

    /** False if a video could not be moved. */
    private suspend fun keepNeeded(): Boolean = try {
        files.listUnkept()
            .filter { file -> ClipName.parse(file.name)?.let { moments.hasAny(it.tripStartEpochMs) } == true }
            .filter { moments.claim(recordingOf(it)) }
            .map { it.renameTo(files.kept(it.name)) }
            .all { it }
    } catch (_: IOException) {
        false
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
        val keptNames = files.listKept().mapTo(mutableSetOf()) { it.name }
        _recordings.value = files.listFinished()
            .map { recordingOf(it, isKept = it.name in keptNames) }
            .sortedByDescending { it.createdAtEpochMs }
    }

    private fun recordingOf(file: File, isKept: Boolean = false): Recording {
        val name = ClipName.parse(file.name)
        return Recording(
            id = file.name,
            // Negative, so that a foreign file can never join a trip.
            tripId = name?.tripStartEpochMs ?: (-1L - file.name.hashCode().toUInt().toLong()),
            createdAtEpochMs = name?.startEpochMs ?: file.lastModified(),
            isDateKnown = name != null,
            durationMs = durationOf(file),
            sizeBytes = file.length(),
            isKept = isKept,
        )
    }

    /** [from], or as soon after as no other clip or trip claims; the clock may have been set back. */
    private fun unusedStart(from: Long): Long {
        val used = clipNames().flatMapTo(mutableSetOf()) { listOf(it.startEpochMs, it.tripStartEpochMs) }
        return generateSequence(from) { it + 1 }.first { it !in used }
    }

    /** Finished, waiting to be saved, and still being written. */
    private fun clipNames(): List<ClipName> =
        (files.openDrafts + (files.listPending() + files.listFinished()).map { it.name }).mapNotNull(ClipName::parse)

    /**
     * A readable file without any duration has no playable footage, so it counts as unreadable.
     */
    private fun durationOf(file: File): Long? =
        if (file.length() == 0L) null else durations.durationMs(file) { video -> inspector.durationMs(video)?.takeIf { it > 0 } }

    private class LruMap(private val maxEntries: Int) :
        LinkedHashMap<String, ByteArray>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, ByteArray>) = size > maxEntries
    }

    private companion object {
        /**
         * An unreadable file below this size holds only headers, no footage. A larger one might hold
         * some, so it stays and is shown as damaged. That includes clips cut off within their first
         * second: CameraX's writer reserves 400,000 bytes at once, but writes its first index later.
         */
        const val MIN_DAMAGED_SIZE = 256 * 1024L
        const val READ_ATTEMPTS = 3
        val READ_RETRY_DELAY = 200.milliseconds
        const val MAX_PARALLEL_THUMBNAILS = 2
        const val THUMBNAIL_CACHE_SIZE = 60
    }
}
