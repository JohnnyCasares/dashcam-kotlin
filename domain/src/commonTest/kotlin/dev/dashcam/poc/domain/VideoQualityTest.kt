package dev.dashcam.poc.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class VideoQualityTest {
    @Test
    fun hourlySizeIncludesSound() {
        assertEquals(4_557_600_000, VideoQuality.High.bytesPerHour)
        assertEquals(2_307_600_000, VideoQuality.Standard.bytesPerHour)
        assertEquals(957_600_000, VideoQuality.SpaceSaver.bytesPerHour)
    }

    @Test
    fun closestQualityIsTheNextLowerOneIfThereIsAny() {
        val all = VideoQuality.entries.toSet()
        for (quality in all) assertEquals(quality, quality.closestIn(all))
        assertEquals(VideoQuality.Standard, VideoQuality.High.closestIn(all - VideoQuality.High))
        assertEquals(VideoQuality.SpaceSaver, VideoQuality.High.closestIn(setOf(VideoQuality.SpaceSaver)))
        assertEquals(VideoQuality.Standard, VideoQuality.SpaceSaver.closestIn(all - VideoQuality.SpaceSaver))
        assertEquals(null, VideoQuality.High.closestIn(emptySet()))
    }
}
