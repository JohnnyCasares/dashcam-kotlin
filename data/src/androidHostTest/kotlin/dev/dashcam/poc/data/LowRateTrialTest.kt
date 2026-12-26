package dev.dashcam.poc.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LowRateTrialTest {
    private val trial = LowRateTrial()

    private fun failsThenNormalWorks(isCertain: Boolean) {
        assertTrue(trial.isWanted)
        trial.onOpeningFailed(isCertain)
        assertFalse(trial.isWanted, "The normal rate has to be tried first")
        trial.onNormalOpened()
    }

    @Test
    fun isGivenUpOnceTheNormalRateOpensWhereItDidNot() {
        trial.onOpeningFailed(isCertain = true)
        assertFalse(trial.isGivenUp)
        trial.onNormalOpened()
        assertTrue(trial.isGivenUp)
        assertFalse(trial.isWanted)
    }

    @Test
    fun oneDoubtfulFailureIsForgiven() {
        failsThenNormalWorks(isCertain = false)
        assertFalse(trial.isGivenUp)
        failsThenNormalWorks(isCertain = false)
        assertTrue(trial.isGivenUp)
    }

    @Test
    fun aRecordingWithPicturesClearsTheDoubt() {
        failsThenNormalWorks(isCertain = false)
        trial.onPictures()
        failsThenNormalWorks(isCertain = false)
        assertFalse(trial.isGivenUp)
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
        assertFalse(trial.isGivenUp)
    }

    @Test
    fun aRecordingWithoutPicturesIsEnough() {
        trial.onNoPictures()
        assertTrue(trial.isGivenUp)
        trial.onPictures()
        trial.onNormalFailed()
        assertTrue(trial.isGivenUp, "Until the next launch")
    }

    @Test
    fun theNormalRateAloneProvesNothing() {
        repeat(5) { trial.onNormalOpened() }
        assertEquals(true to false, trial.isWanted to trial.isGivenUp)
    }
}
