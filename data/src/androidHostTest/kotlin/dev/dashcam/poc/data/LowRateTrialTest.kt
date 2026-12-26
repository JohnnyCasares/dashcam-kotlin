package dev.dashcam.poc.data

import dev.dashcam.poc.domain.RateObstacle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LowRateTrialTest {
    private val preferences = InMemoryPreferences()
    private val trial = newProcess()

    private fun newProcess(cameraIds: List<String> = listOf("0"), version: String = "12 a") =
        LowRateTrial(cameraIds, LowRateResults(preferences, version))

    private fun failsThenNormalWorks(isCertain: Boolean) {
        assertTrue(trial.isWanted)
        trial.onOpeningFailed(isCertain)
        assertFalse(trial.isWanted, "The normal rate has to be tried first")
        trial.onNormalOpened()
    }

    @Test
    fun isGivenUpOnceTheNormalRateOpensWhereItDidNot() {
        trial.onOpeningFailed(isCertain = true)
        assertNull(trial.obstacle)
        trial.onNormalOpened()
        assertEquals(RateObstacle.DoesNotWork, trial.obstacle)
        assertFalse(trial.isWanted)
        assertTrue(newProcess().isWanted, "It cost no recording, so the next launch tries again")
    }

    @Test
    fun oneDoubtfulFailureIsForgiven() {
        failsThenNormalWorks(isCertain = false)
        assertEquals(RateObstacle.SlowStart, trial.obstacle)
        failsThenNormalWorks(isCertain = false)
        assertEquals(RateObstacle.DoesNotWork, trial.obstacle)
    }

    @Test
    fun aSlowStartIsOverOnceTheLowRateOpens() {
        failsThenNormalWorks(isCertain = false)
        trial.onLowOpened()
        assertNull(trial.obstacle)
        failsThenNormalWorks(isCertain = false)
        assertEquals(RateObstacle.DoesNotWork, trial.obstacle, "Opening alone proves nothing")
    }

    @Test
    fun aRecordingWithPicturesClearsTheDoubt() {
        failsThenNormalWorks(isCertain = false)
        trial.onPictures()
        failsThenNormalWorks(isCertain = false)
        assertTrue(trial.isWanted)
    }

    /** A camera that does not work at all says nothing about the rate. */
    @Test
    fun isNotToBlameIfTheNormalRateFailsToo() {
        for (isCertain in listOf(true, false, true)) {
            trial.onOpeningFailed(isCertain)
            trial.onNormalFailed()
            assertTrue(trial.isWanted)
        }
        trial.onNormalOpened()
        assertNull(trial.obstacle)
    }

    @Test
    fun aRecordingWithoutPicturesIsRememberedUntilAnUpdate() {
        trial.onNoPictures()
        for (later in listOf(trial, newProcess())) {
            assertEquals(RateObstacle.DoesNotWork, later.obstacle)
            assertFalse(later.isWanted)
            later.onNormalFailed()
            assertFalse(later.isWanted)
        }
        assertTrue(newProcess(listOf("1")).isWanted, "Another camera")
        assertTrue(newProcess(listOf("0", "1")).isWanted, "Both cameras")
        assertTrue(newProcess(version = "13 a").isWanted, "The app was updated")
        assertTrue(newProcess(version = "12 b").isWanted, "Android was updated")
    }

    @Test
    fun aCameraThatHasWorkedIsGivenUpOnlyUntilTheNextLaunch() {
        trial.onPictures()
        val later = newProcess()
        later.onNoPictures()
        assertEquals(RateObstacle.DoesNotWork, later.obstacle)
        assertFalse(later.isWanted)
        assertTrue(newProcess().isWanted)
        later.tryAnew()
        later.onNoPictures()
        assertTrue(newProcess().isWanted, "Trying anew does not forget that it has worked")
        val updated = newProcess(version = "13 a")
        updated.onNoPictures()
        assertFalse(newProcess(version = "13 a").isWanted, "The update has not worked yet")
    }

    @Test
    fun picturesAfterAllAreRemembered() {
        trial.onNoPictures()
        trial.tryAnew()
        trial.onPictures()
        trial.onNoPictures()
        assertTrue(newProcess().isWanted)
    }

    @Test
    fun theUserCanHaveItTriedAnew() {
        newProcess(listOf("1")).onNoPictures()
        trial.onNoPictures()
        trial.tryAnew()
        assertTrue(trial.isWanted)
        assertNull(trial.obstacle)
        assertTrue(newProcess().isWanted)
        assertFalse(newProcess(listOf("1")).isWanted)
        failsThenNormalWorks(isCertain = false)
        trial.tryAnew()
        failsThenNormalWorks(isCertain = false)
        assertTrue(trial.isWanted, "The earlier doubt is forgotten too")
    }

    @Test
    fun theNormalRateAloneProvesNothing() {
        repeat(5) { trial.onNormalOpened() }
        assertTrue(trial.isWanted)
        assertNull(trial.obstacle)
    }
}
