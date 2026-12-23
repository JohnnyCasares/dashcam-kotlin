package dev.dashcam.poc.data

import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingFilesTest {
    private val root = Files.createTempDirectory("recording-files").toFile()
    private val files = RecordingFiles { root }

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun nameHasLocalTimeAndRoundTrips() {
        val clip = ClipName(1_798_000_180_123, tripStartEpochMs = 1_798_000_000_123)
        val name = clip.toFileName(ZoneId.of("Europe/Madrid"))
        assertEquals("DashCam_20261223_052940_1798000180123_t1798000000123.mp4", name)
        assertEquals(clip, ClipName.parse(name))
    }

    @Test
    fun namesWithoutATripAreTripsOfOneClip() {
        assertEquals(ClipName(1_798_000_000_123, 1_798_000_000_123), ClipName.parse("DashCam_20261223_052640_1798000000123.mp4"))
    }

    @Test
    fun foreignNamesAreNotParsed() {
        listOf(
            "holiday.mp4",
            "DashCam_20261223_052640.mp4",
            "DashCam_x_1.mp4",
            "DashCam_20261223_052640_1_t.mp4",
            "DashCam_20261223_052640_1_t2 (1).mp4",
        ).forEach { assertNull(ClipName.parse(it), it) }
    }

    @Test
    fun finishedVideoIsFoundWhereverItIs() {
        assertEquals(files.unkept("a.mp4"), files.finished("a.mp4"))
        files.unkept("a.mp4").writeText("a")
        assertEquals(files.unkept("a.mp4"), files.finished("a.mp4"))
        files.kept("a.mp4").writeText("a")
        assertEquals(files.kept("a.mp4"), files.finished("a.mp4"))
        assertEquals(listOf(files.kept("a.mp4")), files.listFinished())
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
