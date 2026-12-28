package dev.dashcam.poc.recording

import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.SpaceReport
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.presentation.Strings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingAlertsTest {
    private class FakeDisplay : RecordingAlerts.AlertDisplay {
        val shown = mutableListOf<String>()
        var cancelCount = 0

        override fun showAlert(text: String) {
            shown += text
        }

        override fun cancelAlert() {
            cancelCount++
        }
    }

    private val session = MutableStateFlow(SessionState())
    private val display = FakeDisplay()

    private fun TestScope.alerts(visible: Boolean) =
        RecordingAlerts(session, display, backgroundScope).also {
            it.setAppVisible(visible)
            runCurrent()
        }

    private fun TestScope.end(notice: Notice) {
        session.value = SessionState(notice = null)
        runCurrent()
        session.value = SessionState(notice = notice)
        runCurrent()
    }

    @Test
    fun onlyEndingsTheUserDidNotAskForAlert() = runTest {
        alerts(visible = false)
        val unexpected = StopReason.entries - StopReason.User
        val alerting = unexpected.map { Notice.Saved(it) } +
            unexpected.map { Notice.NotSaved(it) } +
            Notice.SavedLater(setOf("video"), StopReason.Error)
        val silent = listOf(
            Notice.Saved(StopReason.User),
            Notice.NotSaved(StopReason.User),
            Notice.StorageLowCannotStart(),
            Notice.StorageUnavailable(),
            Notice.StartedAgain,
            Notice.FrontCameraOff(missingSeconds = 3),
            Notice.BothCamerasAgain(missingSeconds = 15),
            Notice.StartCancelled(SpaceReport(deletedClips = 1)),
        )
        (alerting + silent).forEach { end(it) }
        assertEquals(alerting.map(Strings::notice), display.shown)
    }

    @Test
    fun alertAboutALateVideoIsReplacedOrRemovedOnceItIsSaved() = runTest {
        alerts(visible = false)
        val savedLater = Notice.SavedLater(setOf("video"), StopReason.LowStorage)
        val saved = Notice.Saved(StopReason.LowStorage)
        end(savedLater)
        session.value = SessionState(notice = saved)
        runCurrent()
        assertEquals(listOf(savedLater, saved).map(Strings::notice), display.shown)
        assertEquals(0, display.cancelCount)

        end(Notice.SavedLater(setOf("video"), StopReason.User))
        session.value = SessionState(notice = Notice.Saved(StopReason.User))
        runCurrent()
        assertEquals(1, display.cancelCount)
    }

    /** The session can hear of the leaving first, and end the recording because of it. */
    @Test
    fun anEndCausedByLeavingAlerts() = runTest {
        val alerts = alerts(visible = true)
        val notice = Notice.NotSaved(StopReason.Background)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            session.value = SessionState(notice = notice)
            alerts.setAppVisible(false)
        }
        runCurrent()
        assertEquals(listOf(Strings.notice(notice)), display.shown)
    }

    @Test
    fun nothingIsPostedWhileTheAppIsVisible() = runTest {
        val alerts = alerts(visible = true)
        end(Notice.Saved(StopReason.LowStorage))
        assertEquals(emptyList(), display.shown)
        // Leaving afterwards must not report what the user has already seen.
        alerts.setAppVisible(false)
        runCurrent()
        assertEquals(emptyList(), display.shown)
    }

    @Test
    fun openingTheAppRemovesTheAlert() = runTest {
        val alerts = alerts(visible = false)
        end(Notice.Saved(StopReason.CameraLost))
        assertEquals(0, display.cancelCount)
        alerts.setAppVisible(true)
        assertEquals(1, display.cancelCount)
    }
}
