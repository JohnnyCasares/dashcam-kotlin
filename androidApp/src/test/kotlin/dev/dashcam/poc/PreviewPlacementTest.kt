package dev.dashcam.poc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PreviewPlacementTest {
    private data class Case(val display: Int, val content: Int) {
        val isTurned = (display + content) % 2 != 0

        // A phone and a picture that are upright at their even rotations.
        val viewWidth = if (display % 2 == 0) 1080f else 2400f
        val viewHeight = if (display % 2 == 0) 2400f else 1080f
        val pictureWidth = if (content % 2 == 0) 720f else 1280f
        val pictureHeight = if (content % 2 == 0) 1280f else 720f

        fun place(whole: Boolean) =
            placePreview(viewWidth, viewHeight, pictureWidth, pictureHeight, display, content, whole)

        fun shownWidth(scale: Float) = scale * if (isTurned) pictureHeight else pictureWidth
        fun shownHeight(scale: Float) = scale * if (isTurned) pictureWidth else pictureHeight
    }

    private val cases = (0..3).flatMap { display -> (0..3).map { content -> Case(display, content) } }

    @Test
    fun pictureTurnsAgainstTheDisplay() {
        for (case in cases) {
            val degrees = case.place(whole = true).degrees
            assertEquals((-90 * (case.display - case.content)).mod(360), degrees.mod(360), "$case")
        }
        assertEquals(0, Case(display = 1, content = 1).place(whole = true).degrees)
        assertEquals(-90, Case(display = 1, content = 0).place(whole = true).degrees)
    }

    @Test
    fun wholePictureFitsAndTouchesTwoEdges() {
        for (case in cases) {
            val scale = case.place(whole = true).scale
            val width = case.shownWidth(scale)
            val height = case.shownHeight(scale)
            assertTrue(width <= case.viewWidth + 0.5f && height <= case.viewHeight + 0.5f, "$case")
            assertTrue(width >= case.viewWidth - 0.5f || height >= case.viewHeight - 0.5f, "$case")
        }
    }

    @Test
    fun croppedPictureCoversTheView() {
        for (case in cases) {
            val scale = case.place(whole = false).scale
            val width = case.shownWidth(scale)
            val height = case.shownHeight(scale)
            assertTrue(width >= case.viewWidth - 0.5f && height >= case.viewHeight - 0.5f, "$case")
        }
    }
}
