package dev.dashcam.poc.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MomentTest {
    /** One minute each, without a gap. */
    private val clips = (0..5).map { clip(startMs = it * 60_000L) }

    private fun clip(startMs: Long, durationMs: Long? = 60_000, tripId: Long = TRIP) =
        recording("$startMs", createdAtEpochMs = TRIP + startMs, durationMs = durationMs).copy(tripId = tripId)

    private fun momentAt(ms: Long) = Moment(TRIP, TRIP + ms, MomentCause.Button)

    private fun neededBy(moment: Moment) = clips.indices.filter { moment.needs(clips[it]) }

    @Test
    fun needsEveryClipWithAnyOfTheSecondsAroundIt() {
        assertEquals(listOf(2), neededBy(momentAt(150_000)))
        assertEquals(listOf(1, 2), neededBy(momentAt(149_999)))
        assertEquals(listOf(2, 3), neededBy(momentAt(150_001)))
        assertEquals(listOf(2, 3), neededBy(momentAt(180_000)))
        assertEquals(listOf(1, 2, 3), neededBy(momentAt(140_000).extendedAt(TRIP + 165_000)))
    }

    @Test
    fun theStartAndTheEndOfTheRecordingCutItOff() {
        assertEquals(listOf(0), neededBy(momentAt(0)))
        assertEquals(listOf(5), neededBy(momentAt(355_000)))
        val nextTrip = clip(startMs = 360_000, tripId = 2)
        assertFalse(momentAt(355_000).needs(nextTrip))
    }

    @Test
    fun aClipWithoutAKnownLengthIsNeededIfItCouldContainAnyOfIt() {
        val moment = momentAt(150_000)
        assertTrue(moment.needs(clip(startMs = 0, durationMs = null)))
        assertTrue(moment.needs(clip(startMs = 179_999, durationMs = null)))
        assertFalse(moment.needs(clip(startMs = 180_000, durationMs = null)))
        assertFalse(moment.needs(clip(startMs = 150_000).copy(isDateKnown = false)))
    }

    @Test
    fun whatTheUserHasFreedIsNeededAgainOnlyIfTheMomentGoesOn() {
        val moment = momentAt(150_000).copy(freedClips = setOf(clips[2].id))
        assertEquals(emptyList(), neededBy(moment))
        assertEquals(listOf(2, 3), neededBy(moment.extendedAt(TRIP + 160_000)))
    }

    @Test
    fun watchingBeginsHalfAMinuteBeforeOrWithTheFirstThingThatIsLeft() {
        val moment = momentAt(125_000)
        assertEquals(PlaybackStart(clips[1].id, 35_000), moment.startIn(clips.reversed()))
        assertEquals(PlaybackStart(clips[2].id, 0), moment.startIn(clips - clips[1]))
        assertEquals(PlaybackStart(clips[2].id, 0), moment.startIn(clips - clips[1] + clips[1].copy(durationMs = null)))
        assertEquals(null, moment.startIn(clips - clips[1] - clips[2]))
        assertEquals(PlaybackStart(clips[0].id, 0), momentAt(5_000).startIn(clips))
    }

    @Test
    fun theFileKeepsEverything() {
        val first = momentAt(10_000).copy(lockedClips = setOf("a", "b"), freedClips = setOf("b"))
        val second = momentAt(100_000).extendedAt(TRIP + 120_000)
        val text = MomentCsv.saved(first) + MomentCsv.locked(first, "a") + MomentCsv.saved(second) +
            MomentCsv.locked(first, "b") + MomentCsv.freed(first, "b")
        assertEquals(listOf(first, second), MomentCsv.parse(TRIP, text))
        assertEquals("saved,10001,button,-19999,40001\n", MomentCsv.saved(first))
    }

    @Test
    fun aMomentThatGoesOnKeepsWhatItLockedAndForgetsWhatWasFreed() {
        val moment = momentAt(10_000)
        val extended = moment.extendedAt(TRIP + 30_000)
        val text = MomentCsv.saved(moment) + MomentCsv.locked(moment, "a") + MomentCsv.freed(moment, "a") +
            MomentCsv.saved(extended)
        assertEquals(listOf(extended.copy(lockedClips = setOf("a"))), MomentCsv.parse(TRIP, text))
    }

    @Test
    fun aMomentTakenBackIsGoneAndTheOthersStay() {
        val first = momentAt(10_000)
        val second = momentAt(90_000)
        val text = MomentCsv.saved(first) + MomentCsv.saved(second) + MomentCsv.takenBack(first)
        assertEquals("taken back,10001\n", MomentCsv.takenBack(first))
        assertEquals(listOf(second), MomentCsv.parse(TRIP, text))
    }

    @Test
    fun aLineThatSaysNothingIsSkipped() {
        val moment = momentAt(10_000)
        val broken = listOf("", "saved", "saved,x,button,1,2", "saved,5,nonsense,1,2", "saved,5,button,1", "locked,7,a", "other,10001,a")
        val text = broken.joinToString("\n", postfix = "\n") + MomentCsv.saved(moment) + broken.joinToString("\n")
        assertEquals(listOf(moment), MomentCsv.parse(TRIP, text))
    }

    @Test
    fun storedKeysNeverChange() {
        assertEquals(listOf("button"), MomentCause.entries.map { it.key })
    }
}
