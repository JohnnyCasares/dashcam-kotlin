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
}
