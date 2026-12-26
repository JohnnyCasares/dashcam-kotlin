package dev.dashcam.poc.domain

import dev.dashcam.poc.domain.RecorderEvent.CameraReady
import dev.dashcam.poc.domain.RecorderEvent.Finished
import dev.dashcam.poc.domain.RecorderEvent.Started
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
class CoolStepsTest {
    private val recorder = FakeVideoRecorder()
    private val repository = FakeRecordingRepository()
    private val camera = FakeCameraCapabilities()
    private val settings = MutableStateFlow(AppSettings())
    private val cool = MutableStateFlow<CoolState?>(null)
    private val problems = mutableListOf<Throwable>()

    private inner class Harness(private val test: TestScope) {
        val session = RecordingSession(
            recorder,
            repository,
            FakeBackgroundCapture(),
            VideoCleanup(repository, FakeSettingsRepository(settings), FakeCleanupStore(), test.backgroundScope, Clock.System, { TimeZone.UTC }),
            settings,
            test.backgroundScope,
        )
        val steps = CoolSteps(session, settings, cool, camera, test.backgroundScope, problems::add)
        val rates get() = recorder.openedConfigs.map { it.pictureRate }
        val coolRate get() = session.state.value.coolRate

        fun level(level: CoolLevel?) {
            cool.value = level?.let { CoolState(it, CoolReason.Battery) }
            test.runCurrent()
        }

        fun change(change: AppSettings.() -> AppSettings) {
            settings.value = settings.value.change()
            test.runCurrent()
        }

        fun emit(event: RecorderEvent) {
            recorder.emit(event)
            test.runCurrent()
        }

        fun ready(picturesPerSecond: Int? = null) = emit(CameraReady(ZoomCapabilities(1f, 10f, false), picturesPerSecond))

        fun open() {
            session.setAppVisible(true)
            session.setCameraWanted(true)
            test.runCurrent()
            ready()
        }

        fun settle() = test.runCurrent()
    }

    private fun stepsTest(block: Harness.() -> Unit) = runTest { Harness(this).block() }

    @Test
    fun onlyAHotPhoneGetsFewerPictures() = stepsTest {
        open()
        level(CoolLevel.Warm)
        assertEquals(1, recorder.openCount)
        level(CoolLevel.Hot)
        assertEquals(listOf(PictureRate.Normal, PictureRate.Low), rates)
        ready(15)
        level(CoolLevel.VeryHot)
        assertEquals(2, recorder.openCount)
        assertEquals(CoolRate(15, isUsed = true), coolRate)
        level(CoolLevel.Warm)
        assertEquals(PictureRate.Normal, rates.last())
    }

    @Test
    fun turnedOffItOnlyWatches() = stepsTest {
        change { copy(coolChoice = CoolChoice.Off) }
        open()
        level(CoolLevel.VeryHot)
        assertEquals(1, recorder.openCount)
        assertEquals(CoolLevel.Normal, steps.level.value)
        change { copy(coolChoice = CoolChoice.Automatic) }
        assertEquals(CoolLevel.VeryHot, steps.level.value)
        assertEquals(2, recorder.openCount)
    }

    @Test
    fun aRateThatWasChosenOrDoesNotExistIsNotTouched() = stepsTest {
        change { copy(pictureRate = PictureRate.Low) }
        open()
        level(CoolLevel.Hot)
        assertNull(coolRate)
        assertEquals(1, recorder.openCount)
        camera.lowRates -= CameraMode.RearOnly
        change { copy(pictureRate = PictureRate.Normal) }
        ready()
        assertNull(coolRate)
        change { copy(cameraMode = CameraMode.FrontAndRear) }
        assertEquals(CoolRate(10, isUsed = false), coolRate)
    }

    @Test
    fun aRateThatFailedIsLeftAloneFromTheNextRecordingOn() = stepsTest {
        camera.lowRates[CameraMode.RearOnly] = LowPictureRate(15, RateObstacle.SlowStart)
        open()
        level(CoolLevel.Hot)
        assertEquals(PictureRate.Low, rates.last(), "One slow start is forgiven")
        ready(15)
        session.start(canRecordSound = true)
        settle()
        camera.lowRates[CameraMode.RearOnly] = LowPictureRate(15, RateObstacle.DoesNotWork)
        emit(Started("draft1", RecordedSound.On))
        session.stop()
        emit(Finished("draft1", FinishCause.Requested))
        assertEquals(PictureRate.Normal, rates.last())
        assertNull(coolRate)
    }

    /** A recording never waits for this answer. */
    @Test
    fun aCameraThatDoesNotAnswerHoldsUpNothing() = stepsTest {
        camera.gate = CompletableDeferred()
        open()
        level(CoolLevel.Hot)
        assertEquals(Phase.Ready, session.state.value.phase)
        session.start(canRecordSound = true)
        settle()
        assertEquals(1, recorder.started.size)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun anErrorChangesNothing() = stepsTest {
        camera.error = NoSuchMethodError("missing")
        open()
        level(CoolLevel.Hot)
        assertEquals(Phase.Ready, session.state.value.phase)
        assertEquals(1, recorder.openCount)
        assertTrue(problems.isNotEmpty())
        camera.error = null
        level(CoolLevel.Normal)
        level(CoolLevel.Hot)
        assertEquals(PictureRate.Low, rates.last())
    }
}
