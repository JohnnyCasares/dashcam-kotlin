package dev.dashcam.poc.data

import dev.dashcam.poc.domain.ClipFigures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClipMeterTest {
    private var nowMs = 1_000L
    private val finished = mutableListOf<ClipFigures>()
    private val meter = ClipMeter(tripId = 5, { nowMs }, onFinished = finished::add)

    /** Arrives as long after the start as it was taken, and [lateMs] more. */
    private fun picture(clip: String, timeMs: Long, lateMs: Long = 0) {
        nowMs = 1_000 + timeMs + lateMs
        meter.picture(clip, timeMs * 1_000)
    }

    @Test
    fun measuresEveryClipAndTheGapBetweenThem() {
        for (time in listOf(0L, 40, 80, 120)) picture("a", time)
        assertTrue(finished.isEmpty())
        for (time in listOf(160L, 200, 550, 590)) picture("b", time)
        assertEquals(ClipFigures(5, 1, 0, 120, 120, null, 4, 0, 40), finished.single())
        meter.finish()
        assertEquals(ClipFigures(5, 2, 160, 430, 430, gapBeforeMs = 40, 4, longPauses = 1, longestPauseMs = 350), finished[1])
        meter.finish()
        assertEquals(2, finished.size)
    }

    @Test
    fun aVideoShorterThanTheTimeItTookIsSeen() {
        picture("a", 0)
        picture("a", 60_000, lateMs = 1_500)
        meter.finish()
        assertEquals(60_000, finished.single().lengthMs)
        assertEquals(61_500, finished.single().clockMs)
    }

    @Test
    fun anotherRecordingOfTheTripGoesOnWhereTheLastOneEnded() {
        for (time in listOf(0L, 40, 80)) picture("a", time)
        for (time in listOf(120L, 160)) picture("b", time, lateMs = 10)
        meter.finish()
        val next = ClipMeter(tripId = 5, { nowMs }, before = meter, finished::add)
        // Counts from 0 again. The first one was held back for 300 ms, so the later ones tell when it was taken.
        for ((time, lateMs) in listOf(0L to 300L, 40L to 260L, 80L to 5L, 120L to 0L)) {
            nowMs = 3_500 + time + lateMs
            next.picture("c", time * 1_000)
        }
        nowMs = 3_660
        next.picture("d", 160_000)
        next.finish()
        val (c, d) = finished.takeLast(2)
        assertEquals(3 to 4, c.number to d.number)
        assertEquals(3_500L - 1_170, c.gapBeforeMs)
        assertEquals(40, d.gapBeforeMs)
        assertEquals(2_500L to 2_660L, c.startMs to d.startMs)
    }

    @Test
    fun anotherTripBeginsAnew() {
        picture("a", 0)
        picture("a", 40)
        meter.finish()
        nowMs = 9_000
        val next = ClipMeter(tripId = 6, { nowMs }, before = meter, finished::add)
        next.picture("b", 0)
        next.finish()
        assertEquals(ClipFigures(6, 1, 0, 0, 0, gapBeforeMs = null, 1, 0, 0), finished.last())
    }

    @Test
    fun aRecordingWithoutPicturesInBetweenKeepsTheGapOfTheOneBefore() {
        picture("a", 0)
        meter.finish()
        val empty = ClipMeter(tripId = 5, { nowMs }, before = meter, finished::add)
        empty.finish()
        nowMs = 4_000
        val next = ClipMeter(tripId = 5, { nowMs }, before = empty, finished::add)
        next.picture("b", 0)
        next.finish()
        assertEquals(2 to 3_000L, finished.last().let { it.number to it.gapBeforeMs })
    }

    @Test
    fun aRecordingWithoutPicturesHasNoFigures() {
        meter.finish()
        assertTrue(finished.isEmpty())
    }
}
