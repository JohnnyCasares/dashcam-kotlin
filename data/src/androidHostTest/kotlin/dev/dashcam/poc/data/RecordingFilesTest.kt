package dev.dashcam.poc.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RecordingFilesTest {
    private val root = Files.createTempDirectory("recording-files").toFile()
    private val files = RecordingFiles { root }

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun nameHasLocalTimeAndRoundTripsTheEpoch() {
        val name = RecordingFiles.nameFor(1_798_000_000_123, ZoneId.of("Europe/Madrid"))
        assertEquals("DashCam_20261223_052640_1798000000123.mp4", name)
        assertEquals(1_798_000_000_123, RecordingFiles.createdAtEpochMs(File(name)))
    }

    @Test
    fun foreignNamesFallBackToLastModified() {
        listOf("holiday.mp4", "DashCam_20261223_052640.mp4", "DashCam_x_1.mp4").forEach { name ->
            val file = files.finished(name)
            file.writeText("video")
            file.setLastModified(1_700_000_000_000)
            assertEquals(1_700_000_000_000, RecordingFiles.createdAtEpochMs(file), name)
        }
    }

    @Test
    fun finishedAndPendingAreSeparateAndOnlyVideosAreListed() {
        files.finished("a.mp4").writeText("a")
        files.finished("notes.txt").writeText("n")
        files.finished("folder.mp4").mkdir()
        files.pending("b.mp4").writeText("b")
        assertEquals(listOf("a.mp4"), files.listFinished().map { it.name })
        assertEquals(listOf("b.mp4"), files.listPending().map { it.name })
    }

    @Test
    fun reportsFreeSpace() {
        assertTrue(files.freeBytes() > 0)
    }

    @Test
    fun unavailableStorageThrows() {
        val unavailable = RecordingFiles { null }
        assertFailsWith<IOException> { unavailable.listFinished() }
        assertFailsWith<IOException> { unavailable.pending("a.mp4") }
        assertFailsWith<IOException> { unavailable.freeBytes() }
    }
}
