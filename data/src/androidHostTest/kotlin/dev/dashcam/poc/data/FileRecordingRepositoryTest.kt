package dev.dashcam.poc.data

import dev.dashcam.poc.domain.LateCommit
import dev.dashcam.poc.domain.RecorderEvent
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
    private var sinceStart = 5_000L
    private val tripClock = TripClock({ clock++ }, { sinceStart })

    private val cacheFile = File(root, "durations")
    private val finishedDirectory = File(root, "recordings")
    private val pendingDirectory = File(root, "recordings-pending")
    private val keptDirectory = File(root, "recordings-kept")

    private fun TestScope.repository() = FileRecordingRepository(
        files,
        inspector,
        DurationCache(cacheFile),
        tripClock,
        UnconfinedTestDispatcher(testScheduler),
    )

    private fun name(epochMs: Long) = ClipName(epochMs).toFileName()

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
    fun tripsWithAnyVideoAreKnownEvenIfItIsNotSavedYet() = runTest {
        fun clip(start: Long, trip: Long) = ClipName(start, trip).toFileName()
        val repository = repository()
        assertEquals(emptySet(), repository.tripIds())
        files.unkept(clip(2, trip = 1)).writeText("10")
        files.kept(clip(5, trip = 4)).writeText("10")
        files.pending(clip(8, trip = 7)).writeText("10")
        files.openDrafts += clip(9, trip = 9)
        files.unkept("holiday.mp4").writeText("10")
        assertEquals(setOf(1L, 4L, 7L, 9L), repository.tripIds())
        storage = null
        assertFailsWith<IOException> { repository.tripIds() }
    }

    @Test
    fun theTimeOfATripCountsFromTheNameOfItsFirstVideo() = runTest {
        val repository = repository()
        files.unkept(name(1_000_000)).also { it.parentFile?.mkdirs() }.writeText("10")
        val draft = repository.createDraft()
        // That name was taken, so the video and the log are both a little later.
        assertEquals(1_000_001, draft.tripId)
        clock -= 900_000
        sinceStart += 10_000
        assertEquals(1_010_001, tripClock.startOfPhoneMs(draft.tripId)!! + sinceStart)
    }

    @Test
    fun aTripCanGoOnWithAnotherRecording() = runTest {
        val repository = repository()
        val first = repository.createDraft()
        // The phone's clock is set back, which the time of a trip does not follow.
        clock -= 500_000
        sinceStart += 8_000
        val second = repository.createDraft(first.tripId)
        assertEquals(first.tripId, second.tripId)
        assertEquals(ClipName(first.tripId + 8_000, first.tripId), ClipName.parse(second.id))
        assertTrue(second.id in files.openDrafts)
        assertEquals(first.tripId + 8_000, tripClock.nowIn(first.tripId))

        val events = mutableListOf<RecorderEvent>()
        val clips = TripClips(second.id, files, events::add)
        assertEquals(second, clips.first)
        val next = clips.start(startUs = 60_000_000) { clip, _ -> clip }
        assertEquals(ClipName(first.tripId + 68_000, first.tripId), ClipName.parse(next.id))
        assertEquals(listOf<RecorderEvent>(RecorderEvent.ClipStarted(second.id, next)), events)
        files.pending(second.id).writeText("10")
        assertEquals(first.tripId, repository.commit(second)?.tripId)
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
        assertNull(repository.commit(RecordingDraft("missing.mp4", tripId = 1)))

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

    // Trips

    private fun clipName(startMs: Long, tripMs: Long) = ClipName(startMs, tripMs).toFileName()

    @Test
    fun clipsOfOneTripAreRecoveredTogether() = runTest {
        pendingDirectory.mkdirs()
        File(pendingDirectory, clipName(1_000, 1_000)).writeText("10")
        File(pendingDirectory, clipName(2_000, 1_000)).writeText("20")
        files.finished("holiday.mp4").writeText("5")
        files.finished("DashCam_20261223_052640_900.mp4").writeText("5")
        val repository = repository()
        assertEquals(2, repository.recoverInterrupted())
        repository.refresh()

        val list = assertNotNull(repository.recordings.value).associateBy { it.createdAtEpochMs }
        assertEquals(listOf(1_000L, 1_000L, 900L), listOf(1_000L, 2_000L, 900L).map { list[it]?.tripId })
        val foreign = list.values.single { !it.isDateKnown }
        assertEquals("holiday.mp4", foreign.id)
        assertTrue(foreign.tripId < 0)
    }

    @Test
    fun newDraftsAvoidTheTimesOfOtherClipsAndTrips() = runTest {
        val repository = repository()
        clock = 1_000
        files.unkept(clipName(1_000, 1_000)).writeText("10")
        files.kept(clipName(1_001, 500)).writeText("10")
        files.pending(clipName(5_000, 1_002)).writeText("10")
        files.openDrafts += clipName(1_003, 1_003)
        assertEquals(ClipName(1_004), ClipName.parse(repository.createDraft().id))
    }

    @Test
    fun clipBeingWrittenSurvivesEveryRefresh() = runTest {
        val repository = repository()
        val clip = clipName(2_000, 1_000)
        files.openDrafts += clip
        files.pending(clip).writeText("10")
        repository.refresh()
        repository.recoverInterrupted()
        assertEquals(listOf(clip), files.listPending().map { it.name })
        assertEquals(emptyList(), repository.recordings.value)

        assertNotNull(repository.commit(RecordingDraft(clip, tripId = 1_000)))
        assertEquals(1_000L, repository.recordings.value?.single()?.tripId)
        assertTrue(files.openDrafts.isEmpty())
    }

    // Keeping

    @Test
    fun keptVideoMovesAndIsOnlyDeletedByHand() = runTest {
        val repository = repository()
        repository.refresh()
        val id = repository.record(10)
        assertTrue(repository.setKept(id, true))
        assertTrue(repository.setKept(id, true))
        assertEquals(listOf(id), keptDirectory.list()?.toList())
        assertEquals(true, repository.recordings.value?.single()?.isKept)
        assertFalse(repository.deleteUnlessKept(id))
        assertNotNull(repository.thumbnail(id))

        assertTrue(repository.setKept(id, false))
        assertEquals(false, repository.recordings.value?.single()?.isKept)
        assertTrue(repository.setKept(id, true))
        assertTrue(repository.delete(id))
        assertEquals(emptyList(), repository.recordings.value)
    }

    @Test
    fun automaticDeletionReportsWhatItDeleted() = runTest {
        val repository = repository()
        repository.refresh()
        val id = repository.record(10)
        assertTrue(repository.deleteUnlessKept(id))
        assertFalse(repository.deleteUnlessKept(id))
        assertEquals(emptyList(), repository.recordings.value)
        assertFalse(repository.setKept(id, true))
        storage = null
        assertFalse(repository.deleteUnlessKept(id))
        assertFalse(repository.setKept(id, true))
    }

    @Test
    fun nameInBothFoldersIsShownAsKeptAndNeverMoved() = runTest {
        val id = clipName(1_000, 1_000)
        files.kept(id).writeText("10")
        files.unkept(id).writeText("2000")
        val repository = repository()
        repository.refresh()
        val shown = assertNotNull(repository.recordings.value).single()
        assertTrue(shown.isKept)
        assertEquals(10L, shown.durationMs)
        assertFalse(repository.setKept(id, false))
        assertFalse(repository.setKept(id, true))
        assertFalse(repository.deleteUnlessKept(id))
        assertEquals("10", files.kept(id).readText())
        assertEquals("2000", files.unkept(id).readText())
    }

    // Durations across launches

    @Test
    fun durationsAreRememberedAcrossLaunches() = runTest {
        repeat(3) { files.finished(name(1_000L + it)).writeText("10") }
        repository().refresh()
        assertEquals(3, inspector.durationCalls)
        files.finished(name(1_000)).writeText("999")
        val restarted = repository()
        restarted.refresh()
        assertEquals(4, inspector.durationCalls)
        assertEquals(listOf(10L, 10L, 999L), restarted.recordings.value?.map { it.durationMs })
    }

    @Test
    fun damagedDurationCacheIsRebuilt() = runTest {
        val id = name(1_000)
        files.finished(id).writeText("10")
        for (content in listOf("", "\u0000\u0001", "10\t2", "x\t2\t$id\n-5\t2\t$id\n0\t2\t$id\n")) {
            cacheFile.writeText(content)
            val repository = repository()
            repository.refresh()
            assertEquals(10L, repository.recordings.value?.single()?.durationMs)
            assertEquals("10\t2\t$id\n", cacheFile.readText())
        }
        assertEquals(4, inspector.durationCalls)
    }

    @Test
    fun durationsOfDeletedVideosAreForgotten() = runTest {
        val repository = repository()
        repository.refresh()
        repository.delete(repository.record(10))
        repository.refresh()
        assertFalse(cacheFile.exists() && cacheFile.readText().isNotEmpty())
    }

    private companion object {
        const val DAMAGED_LIMIT = 256 * 1024
    }
}
