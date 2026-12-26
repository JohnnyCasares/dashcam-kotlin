package dev.dashcam.poc.data

import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.RecordingDraft
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Clips are 10 s long here, with a picture every 100 ms and a keyframe every second. */
class ClipSplitterTest {
    private val root = createTempDirectory().toFile()
    private val files = RecordingFiles { root }
    private val draft = RecordingDraft(ClipName(TRIP_START).toFileName(), TRIP_START)
    private val events = mutableListOf<RecorderEvent>()
    private val writers = mutableListOf<FakeWriter>()
    private val logged = mutableListOf<String>()

    /** Numbers of the samples handed over, and of those written, in any file. */
    private var written = 0
    private var handedOver = 0
    private var openFailures = 0

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private data class Written(val track: Int, val timeMs: Long, val content: Int)

    private inner class FakeWriter(val file: File) : ClipWriter {
        val samples = mutableListOf<Written>()
        var isClosed = false
        var writeError: Exception? = null
        var closeError: Exception? = null

        val pictures get() = samples.filter { it.track == VIDEO }.map { it.timeMs }
        val sounds get() = samples.filter { it.track == SOUND }.map { it.timeMs }

        override fun write(sample: ClipSample, timeUs: Long) {
            assertFalse(isClosed, "written after closing")
            writeError?.let { throw it }
            assertTrue(timeUs >= 0)
            written++
            samples += Written(sample.track, timeUs / 1_000, sample.data.getInt(sample.offset))
        }

        override fun close() {
            assertFalse(isClosed, "closed twice")
            isClosed = true
            closeError?.let { throw it }
        }
    }

    private fun splitter(hasSound: Boolean = true): ClipSplitter {
        val clips = TripClips(draft.id, files, events::add)
        val drafts = mutableMapOf<ClipWriter, RecordingDraft>()
        files.openDrafts += draft.id
        val first = FakeWriter(files.pending(draft.id)).also {
            writers += it
            drafts[it] = draft
        }
        return ClipSplitter(
            first = first,
            clipLengthUs = 10_000_000,
            videoTrack = VIDEO,
            hasSound = hasSound,
            openClip = { startUs ->
                clips.start(startUs) { clip, file ->
                    assertTrue(clip.id in files.openDrafts, "must be registered before the file exists")
                    assertFalse(file.exists())
                    file.writeText("x")
                    if (openFailures > 0) {
                        openFailures--
                        throw IOException("cannot open")
                    }
                    FakeWriter(file).also {
                        writers += it
                        drafts[it] = clip
                    }
                }
            },
            onClosed = { clips.finished(drafts.getValue(it)) },
            log = { message, _ -> logged += message },
        )
    }

    /** The buffer is overwritten afterwards, as the encoder does. */
    private fun ClipSplitter.write(track: Int, timeMs: Long, isKeyFrame: Boolean = false) {
        val data = ByteBuffer.allocate(12).putInt(4, timeMs.toInt())
        handedOver++
        try {
            write(ClipSample(track, timeMs * 1_000, isKeyFrame, flags = 0, data, offset = 4, size = 4))
        } finally {
            data.putInt(4, -1)
        }
    }

    private fun ClipSplitter.picture(timeMs: Long, isKeyFrame: Boolean = timeMs % 1_000 == 0L) =
        write(VIDEO, timeMs, isKeyFrame)

    private fun ClipSplitter.sound(timeMs: Long) = write(SOUND, timeMs)

    /** Pictures and sound from [from] until before [until]; sound is ahead by [soundLead]. */
    private fun ClipSplitter.run(from: Long, until: Long, soundLead: Long = 0) {
        for (time in from until until step 100) {
            if (time + soundLead >= 0) sound(time + soundLead + 50)
            picture(time)
        }
    }

    private fun assertNothingLost() {
        assertEquals(handedOver, written)
        writers.forEach { writer ->
            assertTrue(writer.isClosed)
            assertEquals(0L, writer.pictures.firstOrNull() ?: 0L)
            assertEquals(writer.pictures.sorted(), writer.pictures)
            assertEquals(writer.sounds.sorted(), writer.sounds)
        }
        // Each content is the original time, which must be the start of the file plus the new time.
        writers.forEach { writer ->
            val startMs = checkNotNull(ClipName.parse(writer.file.name)).startEpochMs - TRIP_START
            writer.samples.forEach { assertEquals(it.content.toLong(), startMs + it.timeMs) }
        }
    }

    private fun starts() = writers.map { checkNotNull(ClipName.parse(it.file.name)).startEpochMs - TRIP_START }

    @Test
    fun switchesAtTheFirstKeyFrameThatIsDue() {
        val splitter = splitter()
        splitter.run(0, 10_000)
        splitter.picture(10_000, isKeyFrame = false)
        assertEquals(1, writers.size)
        splitter.run(10_100, 11_500)
        splitter.close()

        assertEquals(listOf(0L, 11_000L), starts())
        assertEquals(10_900L, writers[0].pictures.last())
        assertEquals(listOf(0L, 100L, 200L, 300L, 400L), writers[1].pictures)
        assertEquals(10_950L, writers[0].sounds.last())
        assertEquals(50L, writers[1].sounds.first())
        assertNothingLost()
    }

    @Test
    fun aLongTripIsSplitAgainAndAgainAndReportedInOrder() {
        val splitter = splitter()
        splitter.run(0, 35_000)
        splitter.close()
        assertEquals(listOf(0L, 10_000L, 20_000L, 30_000L), starts())
        val clips = writers.zip(starts()) { writer, startMs ->
            RecordingDraft(writer.file.name, TRIP_START, TRIP_START + startMs)
        }
        assertEquals(
            (1..3).flatMap {
                listOf(
                    RecorderEvent.ClipStarted(draft.id, clips[it]),
                    RecorderEvent.ClipFinished(draft.id, clips[it - 1]),
                )
            },
            events,
        )
        assertTrue(clips.all { ClipName.parse(it.id)?.tripStartEpochMs == TRIP_START })
        assertNothingLost()
    }

    @Test
    fun soundAheadOfThePictureGoesToTheRightClip() {
        val splitter = splitter()
        splitter.run(0, 12_000, soundLead = 700)
        assertEquals(9_950L, writers[0].sounds.last())
        assertTrue(writers[0].isClosed, "sound from after the cut is known already")
        assertEquals(50L, writers[1].sounds.first())
        splitter.close()
        assertNothingLost()
    }

    @Test
    fun soundBehindThePictureGoesToTheRightClip() {
        val splitter = splitter()
        splitter.run(0, 10_500, soundLead = -700)
        assertFalse(writers[0].isClosed)
        splitter.run(10_500, 12_000, soundLead = -700)
        assertTrue(writers[0].isClosed)
        assertEquals(9_950L, writers[0].sounds.last())
        assertEquals(50L, writers[1].sounds.first())
        splitter.close()
        assertNothingLost()
    }

    @Test
    fun withoutASoundTrackTheClipIsClosedAtOnce() {
        val splitter = splitter(hasSound = false)
        for (time in 0L..10_000L step 100) splitter.picture(time)
        assertTrue(writers[0].isClosed)
        splitter.close()
        assertEquals(listOf(0L), writers[1].pictures)
        assertNothingLost()
    }

    @Test
    fun whenSoundEndsTheClipIsClosedTwoSecondsLater() {
        val splitter = splitter()
        splitter.run(0, 9_000)
        for (time in 9_000L until 12_000L step 100) splitter.picture(time)
        assertFalse(writers[0].isClosed)
        splitter.picture(12_000)
        assertTrue(writers[0].isClosed)
        for (time in 12_100L until 23_000L step 100) splitter.picture(time)
        splitter.close()
        assertEquals(listOf(0L, 10_000L, 20_000L), starts())
        assertNothingLost()
    }

    @Test
    fun soundForAClipThatIsAlreadyClosedIsDroppedInsteadOfSpoilingTheNext() {
        val splitter = splitter()
        for (time in 0L..12_000L step 100) splitter.picture(time)
        splitter.sound(9_990)
        splitter.close()
        assertEquals(handedOver - 1, written)
        assertEquals(emptyList(), writers[1].sounds)
        assertEquals(1, logged.size)
    }

    @Test
    fun withoutAKeyFrameTheClipGoesOn() {
        val splitter = splitter()
        splitter.run(0, 10_000)
        for (time in 10_000L until 17_000L step 100) {
            splitter.sound(time + 50)
            splitter.picture(time, isKeyFrame = false)
            if (time == 14_900L) assertEquals(9_950L, writers[0].sounds.last())
        }
        assertEquals(16_950L, writers[0].sounds.last(), "no longer held back")
        splitter.run(17_000, 18_000)
        splitter.close()
        assertEquals(listOf(0L, 17_000L), starts())
        assertNothingLost()
    }

    @Test
    fun heldSoundIsAlsoReleasedWhenNoPictureArrivesAtAll() {
        val splitter = splitter()
        splitter.run(0, 10_000)
        for (time in 10_000L..15_000L step 100) splitter.sound(time)
        assertEquals(15_000L, writers[0].sounds.last())
        splitter.close()
        assertNothingLost()
    }

    @Test
    fun aClipThatCannotBeStartedIsTriedAgainTenSecondsLater() {
        openFailures = 1
        val splitter = splitter()
        splitter.run(0, 10_100, soundLead = 300)
        assertEquals(1, writers.size)
        assertEquals(emptyList(), events)
        assertEquals(setOf(draft.id), files.openDrafts.toSet())
        assertEquals(emptyList(), files.listPending(), "nothing is left of the attempt")
        splitter.run(10_100, 21_000, soundLead = 300)
        splitter.close()
        assertEquals(listOf(0L, 20_000L), starts())
        assertEquals(1, logged.size)
        assertNothingLost()
    }

    @Test
    fun missingStorageDoesNotEndTheRecording() {
        val splitter = splitter()
        splitter.run(0, 9_000)
        root.deleteRecursively()
        root.writeText("not a directory")
        splitter.run(9_000, 12_000)
        splitter.close()
        assertEquals(1, writers.size)
        assertNothingLost()
    }

    @Test
    fun aClipThatCannotBeClosedIsStillReported() {
        val splitter = splitter()
        writers[0].closeError = IOException("cannot close")
        splitter.run(0, 12_000)
        splitter.close()
        assertEquals(RecorderEvent.ClipFinished(draft.id, draft), events[1])
        assertEquals(1, logged.size)
        assertNothingLost()
    }

    @Test
    fun lateSoundThatCannotBeWrittenDoesNotEndTheRecording() {
        val splitter = splitter()
        splitter.run(0, 10_100, soundLead = -500)
        writers[0].writeError = IOException("disk")
        splitter.run(10_100, 12_000, soundLead = -500)
        splitter.close()
        assertEquals(2, writers.size)
        assertTrue(writers.all { it.isClosed })
        assertEquals(handedOver - logged.size, written)
    }

    @Test
    fun aWriteErrorInTheCurrentClipIsPassedOnUnchanged() {
        val splitter = splitter()
        splitter.run(0, 12_000)
        val error = IOException("No space left")
        writers[1].writeError = error
        assertEquals(error, assertFailsWith<IOException> { splitter.picture(12_000) })
        splitter.close()
        assertTrue(writers.all { it.isClosed })
    }

    @Test
    fun closingWithBothClipsOpenClosesTheOlderFirst() {
        val splitter = splitter()
        splitter.run(0, 10_100, soundLead = -500)
        assertFalse(writers[0].isClosed)
        assertEquals(1, events.size)
        splitter.close()
        assertEquals(RecorderEvent.ClipFinished(draft.id, draft), events.last())
        assertNothingLost()
    }

    @Test
    fun closingWhileSoundIsHeldWritesIt() {
        val splitter = splitter()
        splitter.run(0, 10_000, soundLead = 500)
        assertTrue(writers[0].sounds.last() < 10_000)
        splitter.close()
        assertEquals(10_450L, writers[0].sounds.last())
        assertNothingLost()
    }

    @Test
    fun closingAtOnceLeavesOneFile() {
        val splitter = splitter()
        splitter.close()
        assertEquals(1, writers.size)
        assertEquals(emptyList(), events)
        assertNothingLost()
    }

    @Test
    fun closingPassesOnWhatWentWrongAndStillLetsGo() {
        val splitter = splitter()
        splitter.run(0, 10_000, soundLead = 500)
        writers[0].writeError = IOException("No space left")
        assertFailsWith<IOException> { splitter.close() }
        assertTrue(writers[0].isClosed)
    }

    private companion object {
        const val TRIP_START = 1_798_000_000_123
        const val VIDEO = 0
        const val SOUND = 1
    }
}
