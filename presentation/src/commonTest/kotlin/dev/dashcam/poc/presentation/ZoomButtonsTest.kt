package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.Zoom
import dev.dashcam.poc.domain.ZoomCapabilities
import dev.dashcam.poc.domain.ZoomState
import dev.dashcam.poc.presentation.record.ZoomButton
import dev.dashcam.poc.presentation.record.zoomButtons
import kotlin.test.Test
import kotlin.test.assertEquals

class ZoomButtonsTest {
    private fun buttons(
        min: Float = 1f,
        max: Float = 10f,
        hasWideLens: Boolean = false,
        current: Zoom = Zoom.Ratio(1f),
        isBusy: Boolean = false,
        maxCount: Int = 10,
    ) = zoomButtons(ZoomState(current, ZoomCapabilities(min, max, hasWideLens)), isBusy, maxCount)

    private val List<ZoomButton>.labels get() = map { it.label }
    private val List<ZoomButton>.selected get() = filter { it.isSelected }.map { it.label }
    private val List<ZoomButton>.disabled get() = filter { !it.isEnabled }.map { it.label }

    @Test
    fun offersThePresetsTheCameraHas() {
        assertEquals(listOf("1x", "2x", "3x", "5x"), buttons().labels)
        assertEquals(listOf("0.6x", "1x", "2x", "3x", "5x"), buttons(min = 0.6f).labels)
        assertEquals(listOf("1x", "2x"), buttons(max = 2f).labels)
        assertEquals(listOf("Wide", "1x", "2x", "3x", "5x"), buttons(hasWideLens = true).labels)
    }

    @Test
    fun valueBetweenPresetsIsShownOnTheLowerOne() {
        val buttons = buttons(current = Zoom.Ratio(2.4f))
        assertEquals(listOf("1x", "2.4x", "3x", "5x"), buttons.labels)
        assertEquals(listOf("2.4x"), buttons.selected)
        assertEquals(Zoom.Ratio(2f), buttons[1].zoom)
        assertEquals("Zoom 2.4 times", buttons[1].description)
        assertEquals(listOf("10x"), buttons(current = Zoom.Ratio(10f)).selected)
        assertEquals(listOf("0.8x"), buttons(min = 0.6f, current = Zoom.Ratio(0.8f)).selected)
    }

    @Test
    fun narrowScreensDropTheLeastNeeded() {
        assertEquals(listOf("Wide", "1x", "2x", "5x"), buttons(hasWideLens = true, maxCount = 4).labels)
        assertEquals(listOf("Wide", "1x", "2x"), buttons(hasWideLens = true, maxCount = 3).labels)
        assertEquals(listOf("3x"), buttons(current = Zoom.Ratio(3f), maxCount = 3).selected)
    }

    @Test
    fun otherLensIsDisabledOnlyWhileRecording() {
        val numbers = listOf("1x", "2x", "3x", "5x")
        assertEquals(emptyList(), buttons(hasWideLens = true).disabled)
        assertEquals(listOf("Wide"), buttons(hasWideLens = true, isBusy = true).disabled)
        assertEquals(emptyList(), buttons(isBusy = true).disabled)

        val onWide = buttons(hasWideLens = true, current = Zoom.WideLens, isBusy = true)
        assertEquals(numbers, onWide.disabled)
        assertEquals(listOf("Wide"), onWide.selected)
    }
}
