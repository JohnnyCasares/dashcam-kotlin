package dev.dashcam.poc.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class UnseenPreviewTest {
    private var hideCount = 0

    private fun TestScope.preview() = UnseenPreview(backgroundScope) { hideCount++ }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun itIsHiddenTenSecondsAfterTheAppWasLeft() = runTest {
        val preview = preview()
        preview.setAppVisible(false)
        pass(9_999)
        assertEquals(0, hideCount)
        pass(1)
        assertEquals(1, hideCount)
    }

    @Test
    fun aShortLookAtAnotherAppHidesNothing() = runTest {
        val preview = preview()
        repeat(3) {
            preview.setAppVisible(false)
            pass(9_000)
            preview.setAppVisible(true)
            pass(9_000)
        }
        assertEquals(0, hideCount)
    }

    @Test
    fun aRecordingThatBeginsLaterBehindAnotherAppIsHiddenToo() = runTest {
        val preview = preview()
        preview.setAppVisible(false)
        pass(12_000)
        assertEquals(1, hideCount, "There was nothing to hide yet")
        preview.onRecordingStarted()
        pass(10_000)
        assertEquals(2, hideCount)
        pass(60_000)
        assertEquals(2, hideCount)
    }

    @Test
    fun aRecordingThatBeginsInFrontHidesNothing() = runTest {
        val preview = preview()
        preview.setAppVisible(true)
        preview.onRecordingStarted()
        pass(60_000)
        assertEquals(0, hideCount)
    }
}
