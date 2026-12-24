package dev.dashcam.poc.data

import dev.dashcam.poc.domain.ClipFigures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClipMeterTest {
    private var nowMs = 1_000L
    private val finished = mutableListOf<ClipFigures>()
    private val meter = ClipMeter(tripId = 5, { nowMs }, finished::add)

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
    fun aRecordingWithoutPicturesHasNoFigures() {
        meter.finish()
        assertTrue(finished.isEmpty())
    }
}
