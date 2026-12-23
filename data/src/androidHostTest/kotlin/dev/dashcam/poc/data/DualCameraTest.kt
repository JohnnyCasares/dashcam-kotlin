package dev.dashcam.poc.data

import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.RecorderEvent.CameraFailed
import dev.dashcam.poc.domain.RecorderEvent.CameraReady
import dev.dashcam.poc.domain.ZoomCapabilities
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DualCameraTest {
    private val events = mutableListOf<RecorderEvent>()
    private val dual = DualCameraEvents { events += it }
    private val rearReady = CameraReady(ZoomCapabilities(1f, 10f, hasWideLens = false))
    private val frontReady = CameraReady(ZoomCapabilities(1f, 4f, hasWideLens = false))

    @Test
    fun everyPictureStaysInsideTheVideo() {
        for (layout in DualLayout.entries) for (isPortrait in listOf(true, false)) {
            val placement = placementFor(layout, isPortrait)
            for (picture in listOf(placement.rear, placement.front)) {
                assertTrue(abs(picture.offsetX) + picture.scale <= 1.0001f, "$layout $picture")
                assertTrue(abs(picture.offsetY) + picture.scale <= 1.0001f, "$layout $picture")
            }
        }
    }

    @Test
    fun splitPicturesDoNotOverlap() {
        for (isPortrait in listOf(true, false)) {
            val (rear, front) = placementFor(DualLayout.Split, isPortrait)
            val reach = rear.scale + front.scale - 0.0001f
            assertTrue(abs(rear.offsetX - front.offsetX) >= reach || abs(rear.offsetY - front.offsetY) >= reach)
        }
    }

    @Test
    fun insetShowsTheWholeRoad() {
        for (isPortrait in listOf(true, false)) {
            assertEquals(PicturePlacement(1f, 0f, 0f), placementFor(DualLayout.Inset, isPortrait).rear)
        }
    }

    @Test
    fun readyOnlyWhenBothAreWithTheZoomOfTheRear() {
        dual.onFront(frontReady)
        assertEquals(emptyList(), events)
        dual.onRear(rearReady)
        assertEquals(listOf<RecorderEvent>(rearReady), events)
    }

    @Test
    fun orderOfReadinessDoesNotMatter() {
        dual.onRear(rearReady)
        assertEquals(emptyList(), events)
        dual.onFront(frontReady)
        assertEquals(listOf<RecorderEvent>(rearReady), events)
    }

    @Test
    fun unexplainedFailureNamesTheFrontCamera() {
        dual.onFront(CameraFailed(CameraProblem.Unknown))
        dual.onRear(CameraFailed(CameraProblem.Unknown))
        assertEquals(
            listOf<RecorderEvent>(CameraFailed(CameraProblem.FrontCamera), CameraFailed(CameraProblem.Unknown)),
            events,
        )
    }

    @Test
    fun knownCausesAreKeptForBothCameras() {
        for (problem in listOf(CameraProblem.InUse, CameraProblem.Disabled)) {
            events.clear()
            dual.onFront(CameraFailed(problem))
            dual.onRear(CameraFailed(problem))
            assertEquals(List<RecorderEvent>(2) { CameraFailed(problem) }, events)
        }
    }
}
