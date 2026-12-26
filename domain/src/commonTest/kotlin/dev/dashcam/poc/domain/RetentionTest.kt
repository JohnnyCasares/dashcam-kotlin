package dev.dashcam.poc.domain

import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class RetentionTest {
    private val madrid = TimeZoneContext.System.get("Europe/Madrid")
    private val now = Instant.parse("2026-12-23T12:00:00Z")

    private fun cutoff(count: Int, unit: RetentionUnit, at: String, zone: TimeZone = TimeZone.UTC) =
        RetentionPeriod(count, unit).cutoff(Instant.parse(at), zone).toString()

    @Test
    fun everyUnitCountsByCalendar() {
        val at = "2026-12-23T12:00:00Z"
        assertEquals("2026-12-20T12:00:00Z", cutoff(3, RetentionUnit.Days, at))
        assertEquals("2026-12-09T12:00:00Z", cutoff(2, RetentionUnit.Weeks, at))
        assertEquals("2026-09-23T12:00:00Z", cutoff(3, RetentionUnit.Months, at))
        assertEquals("2024-12-23T12:00:00Z", cutoff(2, RetentionUnit.Years, at))
        assertEquals("1927-12-23T12:00:00Z", cutoff(99, RetentionUnit.Years, at))
    }

    @Test
    fun shorterMonthsAndLeapYears() {
        assertEquals("2027-02-28T10:00:00Z", cutoff(1, RetentionUnit.Months, "2027-03-31T10:00:00Z"))
        assertEquals("2028-02-29T10:00:00Z", cutoff(1, RetentionUnit.Months, "2028-03-31T10:00:00Z"))
        assertEquals("2027-02-28T10:00:00Z", cutoff(1, RetentionUnit.Years, "2028-02-29T10:00:00Z"))
    }

    @Test
    fun aDayAcrossSummerTimeKeepsTheLocalTime() {
        assertEquals("2026-03-28T11:00:00Z", cutoff(1, RetentionUnit.Days, "2026-03-29T10:00:00Z", madrid))
        assertEquals("2026-10-24T10:00:00Z", cutoff(1, RetentionUnit.Days, "2026-10-25T11:00:00Z", madrid))
    }

    @Test
    fun countsOutOfRangeDoNotExist() {
        assertFailsWith<IllegalArgumentException> { RetentionPeriod(0, RetentionUnit.Days) }
        assertFailsWith<IllegalArgumentException> { RetentionPeriod(100, RetentionUnit.Days) }
    }

    private fun clip(id: String, age: kotlin.time.Duration) = recording(id, (now - age).toEpochMilliseconds())

    private fun expired(vararg clips: Recording, inUse: Set<String> = emptySet()) =
        expiredClips(clips.toList(), cutoff = now - 2.days, now, inUse).map { it.id }

    @Test
    fun onlyClipsFromBeforeTheCutoffExpireOldestFirst() {
        assertEquals(
            listOf("older", "old"),
            expired(clip("new", 1.days), clip("exact", 2.days), clip("old", 2.days + 1.milliseconds), clip("older", 9.days)),
        )
    }

    @Test
    fun nothingDoubtfulExpires() {
        val old = clip("old", 9.days)
        assertEquals(emptyList(), expired(old.copy(isKept = true)))
        assertEquals(emptyList(), expired(old.copy(isDateKnown = false)))
        assertEquals(emptyList(), expired(old, inUse = setOf("old")))
        // A cutoff in the future cannot make a clip from the future old.
        assertEquals(emptyList(), expiredClips(listOf(clip("future", (-1).hours)), now + 5.days, now, emptySet()))
    }

    @Test
    fun damagedClipsHaveADayOfGrace() {
        val damaged = clip("damaged", 5.hours).copy(durationMs = null)
        assertEquals(emptyList(), expiredClips(listOf(damaged), now - 1.hours, now, emptySet()))
        assertEquals(listOf("damaged"), expired(clip("damaged", 3.days).copy(durationMs = null)))
    }

    @Test
    fun spaceComesFromTheOldestAndFromTheRunningTripLast() {
        val clips = listOf(
            clip("running1", 9.days).copy(tripId = 7),
            clip("running2", 1.hours).copy(tripId = 7),
            clip("new", 2.hours).copy(tripId = 5),
            clip("old", 5.days).copy(tripId = 3),
        )
        fun order(runningTrip: Long?) = clipsForSpace(clips, runningTrip, now, emptySet()).map { it.id }
        assertEquals(listOf("old", "new", "running1", "running2"), order(7))
        assertEquals(listOf("running1", "old", "new", "running2"), order(null))
    }

    @Test
    fun theRunningTripIsWorthMoreThanWhatIsNeededFromOlderOnes() {
        val clips = listOf(
            clip("running1", 3.hours).copy(tripId = 7),
            clip("needed new", 2.days),
            clip("needed old", 9.days),
            clip("new", 1.days),
            clip("old", 8.days),
            clip("kept", 20.days).copy(isKept = true),
            clip("running2", 1.hours).copy(tripId = 7),
        )
        assertEquals(
            listOf("old", "new", "needed old", "needed new", "running1", "running2"),
            clipsForSpace(clips, 7, now, emptySet(), needed = setOf("needed old", "needed new", "kept")).map { it.id },
        )
    }

    @Test
    fun nothingDoubtfulGoesForSpaceButDamagedDoes() {
        val clip = clip("clip", 1.hours)
        fun ids(clip: Recording, inUse: Set<String> = emptySet()) =
            clipsForSpace(listOf(clip), null, now, inUse).map { it.id }
        assertEquals(listOf("clip"), ids(clip.copy(durationMs = null)))
        assertEquals(emptyList(), ids(clip.copy(isKept = true)))
        assertEquals(emptyList(), ids(clip.copy(isDateKnown = false)))
        assertEquals(emptyList(), ids(clip.copy(sizeBytes = 0)))
        assertEquals(emptyList(), ids(clip, inUse = setOf("clip")))
        assertEquals(emptyList(), ids(clip("clip", (-1).hours)))
    }

    @Test
    fun aClockThatJumpedIsNotTrusted() {
        assertEquals(AgeCheck.Skip, ageCheck(now, now + 1.milliseconds, hasExpired = true))
        assertEquals(AgeCheck.Skip, ageCheck(now, now + 1.milliseconds, hasExpired = false))
        assertEquals(AgeCheck.Run, ageCheck(now, now, hasExpired = true))
        assertEquals(AgeCheck.Run, ageCheck(now, now - 7.days, hasExpired = true))
        assertEquals(AgeCheck.Ask, ageCheck(now, now - 7.days - 1.milliseconds, hasExpired = true))
        assertEquals(AgeCheck.Run, ageCheck(now, now - 60.days, hasExpired = false))
        assertEquals(AgeCheck.Ask, ageCheck(now, lastRun = null, hasExpired = true))
        assertEquals(AgeCheck.Run, ageCheck(now, lastRun = null, hasExpired = false))
    }

    @Test
    fun keptVideosAreHalfWhenNothingElseCouldTakeMoreThanThey() {
        val kept = clip("kept", 1.days).copy(sizeBytes = 100, isKept = true)
        val other = clip("other", 1.days).copy(sizeBytes = 40)
        assertTrue(isHalfKept(listOf(kept, other), freeBytes = 60))
        assertFalse(isHalfKept(listOf(kept, other), freeBytes = 61))
        assertFalse(isHalfKept(listOf(other), freeBytes = 0))
        assertFalse(isHalfKept(emptyList(), freeBytes = 0))
    }
}
