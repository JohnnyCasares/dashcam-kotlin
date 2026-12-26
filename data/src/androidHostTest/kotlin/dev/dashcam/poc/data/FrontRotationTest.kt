package dev.dashcam.poc.data

import android.view.Surface
import kotlin.test.Test
import kotlin.test.assertEquals

class FrontRotationTest {
    private var display = Surface.ROTATION_0
    private val rotation = FrontRotation { display }

    private fun turn(to: Int) {
        display = to
        rotation.onDisplayChanged()
    }

    @Test
    fun turningThePhoneInFrontCounts() {
        rotation.setInFront(true)
        for (turned in listOf(Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270, Surface.ROTATION_0)) {
            turn(turned)
            assertEquals(turned, rotation.value.value)
        }
    }

    @Test
    fun anotherAppOrTheLockScreenDoesNotCount() {
        rotation.setInFront(true)
        turn(Surface.ROTATION_90)
        rotation.setInFront(false)
        turn(Surface.ROTATION_0)
        assertEquals(Surface.ROTATION_90, rotation.value.value)
    }

    @Test
    fun comingBackCountsAtOnce() {
        rotation.setInFront(true)
        turn(Surface.ROTATION_90)
        rotation.setInFront(false)
        turn(Surface.ROTATION_270)
        rotation.setInFront(true)
        assertEquals(Surface.ROTATION_270, rotation.value.value)
    }

    /** The process can begin while the home screen is still shown upright. */
    @Test
    fun whatTheDisplayWasBeforeTheAppCameToTheFrontIsForgotten() {
        display = Surface.ROTATION_90
        rotation.onDisplayChanged()
        assertEquals(Surface.ROTATION_0, rotation.value.value)
        rotation.setInFront(true)
        assertEquals(Surface.ROTATION_90, rotation.value.value)
    }
}
