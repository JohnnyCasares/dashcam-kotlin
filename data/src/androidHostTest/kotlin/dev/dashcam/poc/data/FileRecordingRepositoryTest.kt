package dev.dashcam.poc.data

import dev.dashcam.poc.domain.LateCommit
import dev.dashcam.poc.domain.RecordingDraft
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class FileRecordingRepositoryTest {
    /** Reads the duration from the file's text; anything that is not a number is unreadable. */
    private class FakeInspector : VideoInspector {
        var durationCalls = 0

        /** So many reads fail before the file's content counts. */
        var temporaryFailures = 0
        val thumbnailCalls = mutableListOf<String>()

        override fun durationMs(file: File): Long? {
            durationCalls++
            if (temporaryFailures > 0) {
                temporaryFailures--
                return null
            }
            return file.readText().trimEnd('\u0000').toLongOrNull()
        }

        override fun thumbnail(file: File): ByteArray? {
            thumbnailCalls += file.name
            return if (file.exists()) file.name.encodeToByteArray() else null
        }
    }

    private val root = Files.createTempDirectory("recordings").toFile()
    private var storage: File? = root
    private val files = RecordingFiles { storage }
    private val inspector = FakeInspector()
    private var clock = 1_000_000L

    private val finishedDirectory = File(root, "recordings")
    private val pendingDirectory = File(root, "recordings-pending")

    private fun TestScope.repository() =
        FileRecordingRepository(files, inspector, { clock++ }, UnconfinedTestDispatcher(testScheduler))

    private fun name(epochMs: Long) = RecordingFiles.nameFor(epochMs)

    private suspend fun FileRecordingRepository.record(durationMs: Long): String {
        val draft = createDraft()
        files.pending(draft.id).writeText("$durationMs")
        return assertNotNull(commit(draft)).id
    }

    @AfterTest
    fun cleanUp() {
        root.setWritable(true)
        root.walkTopDown().forEach { it.setWritable(true) }
        root.deleteRecursively()
    }

    @Test
    fun listIsNullUntilRefreshedThenNewestFirst() = runTest {
        files.finished(name(2_000)).writeText("20")
        files.finished(name(3_000)).writeText("30")
        files.finished(name(1_000)).writeText("10")
        val foreign = files.finished("holiday.mp4")
        foreign.writeText("5")
        foreign.setLastModified(2_500)

        val repository = repository()
        assertNull(repository.recordings.value)
        repository.refresh()

        val list = assertNotNull(repository.recordings.value)
        assertEquals(listOf(name(3_000), "holiday.mp4", name(2_000), name(1_000)), list.map { it.id })
        assertEquals(listOf(30L, 5L, 20L, 10L), list.map { it.durationMs })
        assertEquals(3_000, list.first().createdAtEpochMs)
        assertEquals(2, list.first().sizeBytes)
    }

    @Test
    fun durationsAreReadOncePerFileAndSize() = runTest {
        val file = files.finished(name(1_000))
        file.writeText("10")
        val repository = repository()
        repository.refresh()
        repository.refresh()
        assertEquals(1, inspector.durationCalls)

        file.writeText("1000")
        repository.refresh()
        assertEquals(1_000L, repository.recordings.value?.single()?.durationMs)
        assertEquals(2, inspector.durationCalls)
    }

    @Test
    fun pendingFilesAreNeverListed() = runTest {
        val repository = repository()
        val draft = repository.createDraft()
        files.pending(draft.id).writeText("10")
        repository.refresh()
        assertEquals(emptyList(), repository.recordings.value)
        assertTrue(files.listFinished().isEmpty())
    }

    @Test
    fun commitMovesReadableVideoAndPublishesIt() = runTest {
        val repository = repository()
        repository.refresh()
        val id = repository.record(durationMs = 1_234)
        assertEquals(listOf(id), files.listFinished().map { it.name })
        assertTrue(files.listPending().isEmpty())
        val published = assertNotNull(repository.recordings.value).single()
        assertEquals(id, published.id)
        assertEquals(1_234L, published.durationMs)
    }

    @Test
    fun commitDropsMissingEmptyAndHeaderOnlyFiles() = runTest {
        val repository = repository()
        assertNull(repository.commit(RecordingDraft("missing.mp4")))

        val contents = listOf(ByteArray(0), ByteArray(DAMAGED_LIMIT - 1), "0".encodeToByteArray())
        contents.forEach { content ->
            val draft = repository.createDraft()
            files.pending(draft.id).writeBytes(content)
            assertNull(repository.commit(draft))
        }
        assertTrue(files.listPending().isEmpty())
        assertTrue(files.listFinished().isEmpty())
    }

    @Test
    fun commitKeepsLargeUnreadableFileAsDamaged() = runTest {
        val repository = repository()
        repository.refresh()
        listOf(ByteArray(DAMAGED_LIMIT), "0".encodeToByteArray().copyOf(DAMAGED_LIMIT)).forEach { content ->
            val draft = repository.createDraft()
            files.pending(draft.id).writeBytes(content)
            val recording = assertNotNull(repository.commit(draft))
            assertNull(recording.durationMs)
            assertEquals(recording, repository.recordings.value?.first())
            assertTrue(repository.delete(recording.id))
        }
    }

    @Test
    fun commitThrowsAndKeepsTheDraftWhenItCannotBeMoved() = runTest {
        val repository = repository()
        val draft = repository.createDraft()
        files.pending(draft.id).writeText("10")
        // A non-empty directory with the target's name makes the rename fail.
        File(finishedDirectory, "${draft.id}/blocker").mkdirs()
        assertFailsWith<IOException> { repository.commit(draft) }
        assertTrue(files.pending(draft.id).exists())
    }

    @Test
    fun failedCommitIsRecoveredByTheNextRefreshOfTheSameProcess() = runTest {
        val repository = repository()
        val failed = repository.createDraft()
        val active = repository.createDraft()
        files.pending(failed.id).writeText("10")
        files.pending(active.id).writeText("20")
        val blocker = File(finishedDirectory, failed.id)
        File(blocker, "blocker").mkdirs()
        assertFailsWith<IOException> { repository.commit(failed) }
        repository.refresh()
        assertEquals(emptyList(), repository.recordings.value)
        assertEquals(setOf(failed.id, active.id), files.listPending().map { it.name }.toSet())

        blocker.deleteRecursively()
        repository.refresh()
        assertEquals(listOf(failed.id), repository.recordings.value?.map { it.id })
        assertEquals(listOf(active.id), files.listPending().map { it.name })
    }

    @Test
    fun commitOnUnavailableStorageIsRecoveredOnceItReturns() = runTest {
        val repository = repository()
        val draft = repository.createDraft()
        files.pending(draft.id).writeText("10")
        storage = null
        assertFailsWith<IOException> { repository.commit(draft) }
        assertEquals(mapOf(draft.id to LateCommit.Waiting), repository.lateCommits.value)
        storage = root
        assertEquals(1, repository.recoverInterrupted())
        assertEquals(mapOf(draft.id to LateCommit.Saved), repository.lateCommits.value)
        assertEquals(listOf(draft.id), files.listFinished().map { it.name })
    }

    @Test
    fun lateDraftWithoutFootageIsReportedAsDropped() = runTest {
        val repository = repository()
        val draft = repository.createDraft()
        files.pending(draft.id).writeBytes(ByteArray(100))
        storage = null
        assertFailsWith<IOException> { repository.commit(draft) }
        storage = root
        repository.refresh()
        assertEquals(mapOf(draft.id to LateCommit.Dropped), repository.lateCommits.value)
        assertEquals(emptyList(), files.listPending())
        assertEquals(emptyList(), repository.recordings.value)
    }

    @Test
    fun lateDraftThatStillCannotBeMovedKeepsWaiting() = runTest {
        val repository = repository()
        val draft = repository.createDraft()
        files.pending(draft.id).writeText("10")
        File(finishedDirectory, "${draft.id}/blocker").mkdirs()
        assertFailsWith<IOException> { repository.commit(draft) }
        repository.refresh()
        assertEquals(mapOf(draft.id to LateCommit.Waiting), repository.lateCommits.value)
    }

    @Test
    fun shortVideoSurvivesTemporaryReadFailures() = runTest {
        val repository = repository()
        repository.refresh()
        inspector.temporaryFailures = 2
        val id = repository.record(durationMs = 700)
        assertEquals(700L, repository.recordings.value?.single { it.id == id }?.durationMs)
    }

    @Test
    fun failedReadsAreNotCached() = runTest {
        files.finished(name(1_000)).writeText("10")
        val repository = repository()
        inspector.temporaryFailures = 2
        repository.refresh()
        assertNull(repository.recordings.value?.single()?.durationMs)
        repository.refresh()
        assertEquals(10L, repository.recordings.value?.single()?.durationMs)
    }

    @Test
    fun recoveryCommitsOldDraftsAndSkipsTheActiveOne() = runTest {
        val repository = repository()
        repository.refresh()
        pendingDirectory.mkdirs()
        File(pendingDirectory, name(1_000)).writeText("10")
        File(pendingDirectory, name(2_000)).writeText("20")
        File(pendingDirectory, name(3_000)).writeBytes(ByteArray(100))
        val active = repository.createDraft()
        files.pending(active.id).writeText("30")

        assertEquals(2, repository.recoverInterrupted())
        assertEquals(listOf(name(2_000), name(1_000)), repository.recordings.value?.map { it.id })
        assertEquals(listOf(active.id), files.listPending().map { it.name })
        assertNotNull(repository.commit(active))
    }

    @Test
    fun recoveryContinuesAfterAFileThatCannotBeMoved() = runTest {
        pendingDirectory.mkdirs()
        File(pendingDirectory, name(1_000)).writeText("10")
        File(pendingDirectory, name(2_000)).writeText("20")
        File(finishedDirectory, "${name(1_000)}/blocker").mkdirs()
        assertEquals(1, repository().recoverInterrupted())
        assertEquals(listOf(name(1_000)), files.listPending().map { it.name })
    }

    @Test
    fun discardRemovesOnlyThatDraft() = runTest {
        val repository = repository()
        val first = repository.createDraft()
        val second = repository.createDraft()
        files.pending(first.id).writeText("10")
        files.pending(second.id).writeText("10")
        repository.discard(first)
        assertEquals(listOf(second.id), files.listPending().map { it.name })
    }

    @Test
    fun deleteRemovesOnlyThatVideo() = runTest {
        val repository = repository()
        repository.refresh()
        val first = repository.record(10)
        val second = repository.record(20)
        assertTrue(repository.delete(first))
        assertEquals(listOf(second), repository.recordings.value?.map { it.id })
        assertEquals(listOf(second), files.listFinished().map { it.name })
    }

    @Test
    fun deleteReportsFailure() = runTest {
        val repository = repository()
        File(finishedDirectory, "stuck.mp4/blocker").mkdirs()
        assertFalse(repository.delete("stuck.mp4"))
        storage = null
        assertFalse(repository.delete("any.mp4"))
    }

    @Test
    fun thumbnailsAreCachedUntilDeleted() = runTest {
        val repository = repository()
        val id = repository.record(10)
        assertContentEquals(id.encodeToByteArray(), repository.thumbnail(id))
        assertContentEquals(id.encodeToByteArray(), repository.thumbnail(id))
        assertEquals(listOf(id), inspector.thumbnailCalls)
        repository.delete(id)
        assertNull(repository.thumbnail(id))
    }

    @Test
    fun onlyTheMostRecentThumbnailsAreCached() = runTest {
        val repository = repository()
        val ids = List(61) { repository.record(10) }
        ids.forEach { repository.thumbnail(it) }
        repository.thumbnail(ids.last())
        assertEquals(61, inspector.thumbnailCalls.size)
        repository.thumbnail(ids.first())
        assertEquals(62, inspector.thumbnailCalls.size)
    }

    @Test
    fun unavailableStorageThrows() = runTest {
        storage = null
        val repository = repository()
        assertFailsWith<IOException> { repository.createDraft() }
        assertFailsWith<IOException> { repository.refresh() }
        assertFailsWith<IOException> { repository.freeBytes() }
        assertNull(repository.thumbnail("any.mp4"))
        assertNull(repository.recordings.value)
    }

    private companion object {
        const val DAMAGED_LIMIT = 256 * 1024
    }
}
