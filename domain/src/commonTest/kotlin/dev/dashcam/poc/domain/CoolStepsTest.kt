package dev.dashcam.poc.domain

import dev.dashcam.poc.domain.RecorderEvent.CameraReady
import dev.dashcam.poc.domain.RecorderEvent.Finished
import dev.dashcam.poc.domain.RecorderEvent.Started
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class CoolStepsTest {
    private val recorder = FakeVideoRecorder()
    private val repository = FakeRecordingRepository()
    private val camera = FakeCameraCapabilities()
    private val settings = MutableStateFlow(AppSettings())
    private val cool = MutableStateFlow<CoolState?>(null)
    private val problems = mutableListOf<Throwable>()

    private inner class Harness(private val test: TestScope, heatPatience: Duration) {
        val session = RecordingSession(
            recorder,
            repository,
            FakeBackgroundCapture(),
            VideoCleanup(repository, FakeSettingsRepository(settings), FakeCleanupStore(), test.backgroundScope, Clock.System, { TimeZone.UTC }),
            settings,
            test.backgroundScope,
            heatPatience = heatPatience,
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

        fun pass(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }
    }

    private fun stepsTest(heatPatience: Duration = Duration.ZERO, block: Harness.() -> Unit) =
        runTest { Harness(this, heatPatience).block() }

    private fun waitingTest(block: Harness.() -> Unit) = stepsTest(heatPatience = 300.milliseconds) {
        session.setCameraWanted(true)
        settle()
        block()
    }

    @Test
    fun onAHotPhoneTheCameraIsOpenedOnlyOnce() = waitingTest {
        assertEquals(Phase.Opening, session.state.value.phase)
        pass(100)
        assertEquals(emptyList(), rates)
        level(CoolLevel.Hot)
        assertEquals(listOf(PictureRate.Low), rates)
        ready(15)
        assertEquals(Phase.Ready, session.state.value.phase)
        assertEquals(1, recorder.openCount)
        // The next change does not wait for anything.
        level(CoolLevel.Normal)
        assertEquals(listOf(PictureRate.Low, PictureRate.Normal), rates)
    }

    @Test
    fun aCoolPhoneOpensAsSoonAsThatIsKnown() = waitingTest {
        level(CoolLevel.Normal)
        assertEquals(listOf(PictureRate.Normal), rates)
    }

    @Test
    fun withoutAnAnswerTheCameraOpensAnyway() = waitingTest {
        pass(299)
        assertEquals(emptyList(), rates)
        pass(1)
        assertEquals(listOf(PictureRate.Normal), rates)
    }

    @Test
    fun onAHotPhoneItWaitsLongerForWhatTheCameraCan() = waitingTest {
        val gate = CompletableDeferred<Unit>()
        camera.gate = gate
        level(CoolLevel.Hot)
        pass(500)
        // Asking anew because of this would begin the waiting again.
        session.start(canRecordSound = true)
        settle()
        pass(400)
        assertEquals(emptyList(), rates)
        gate.complete(Unit)
        settle()
        assertEquals(listOf(PictureRate.Low), rates)
        ready(15)
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun aCameraThatDoesNotAnswerIsOpenedAnyway() = waitingTest {
        camera.gate = CompletableDeferred()
        level(CoolLevel.Hot)
        pass(999)
        assertEquals(emptyList(), rates)
        pass(1)
        assertEquals(listOf(PictureRate.Normal), rates)
    }

    @Test
    fun ifItIsOffOrOfNoUseNothingIsWaitedFor() {
        listOf(AppSettings(coolChoice = CoolChoice.Off), AppSettings(pictureRate = PictureRate.Low)).forEach {
            settings.value = it
            recorder.openedConfigs.clear()
            waitingTest { assertEquals(1, recorder.openCount) }
        }
    }

    @Test
    fun leavingMeanwhileOpensNothing() = waitingTest {
        session.setCameraWanted(false)
        pass(1_000)
        assertEquals(0, recorder.openCount)
        session.setCameraWanted(true)
        settle()
        assertEquals(0, recorder.openCount, "What was known before is old")
        pass(300)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun pressingRecordMeanwhileIsNotLost() = waitingTest {
        session.start(canRecordSound = true)
        settle()
        assertEquals(0, recorder.openCount)
        level(CoolLevel.Hot)
        assertEquals(listOf(PictureRate.Low), rates)
        ready(15)
        assertEquals(1, recorder.started.size)
        session.stop()
        assertEquals(1, recorder.openCount)
    }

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

    private fun Harness.recordWithBoth() {
        change { copy(cameraMode = CameraMode.FrontAndRear) }
        session.setCameraWanted(true)
        settle()
        emit(CameraReady(ZoomCapabilities(1f, 10f, false), usesBothCameras = true))
        session.start(canRecordSound = true)
        settle()
        emit(Started("draft1", RecordedSound.On))
        recordUntil(6_000)
    }

    private fun Harness.recordUntil(ms: Long) = emit(RecorderEvent.Progress("draft1", ms, RecordedSound.On))

    private val Harness.isChanging get() = session.state.value.restart == Restart.VeryHot

    @Test
    fun aPhoneThatStaysVeryHotLeavesTheFrontCameraOut() = stepsTest {
        recordWithBoth()
        recordUntil(100_000)
        level(CoolLevel.VeryHot)
        recordUntil(219_999)
        assertTrue(!isChanging)
        recordUntil(220_000)
        assertTrue(isChanging)
        emit(Finished("draft1", FinishCause.Requested))
        val opened = recorder.openedConfigs.last()
        assertEquals(null to PictureRate.Low, opened.dualLayout to opened.pictureRate)
        assertTrue(CameraMode.RearOnly to Zoom.Ratio(1f) in camera.asked)
    }

    @Test
    fun aRearCameraWithoutALowRateRecordsAsUsual() {
        val gates = listOf<FakeCameraCapabilities.() -> Unit>({ lowRates.remove(CameraMode.RearOnly) }, { gate = CompletableDeferred() }, { error = Error("broken") })
        for (setUp in gates) {
            repository.draftCount = 0
            stepsTest {
                recordWithBoth()
                level(CoolLevel.VeryHot)
                camera.setUp()
                recordUntil(130_000)
                pass(1_000)
                assertTrue(isChanging)
                emit(Finished("draft1", FinishCause.Requested))
                assertEquals(null to PictureRate.Normal, recorder.openedConfigs.last().let { it.dualLayout to it.pictureRate })
                camera.lowRates[CameraMode.RearOnly] = LowPictureRate(15)
                camera.gate = null
                camera.error = null
            }
        }
    }

    @Test
    fun whoeverIsNotVeryHotLongEnoughKeepsBoth() = stepsTest {
        recordWithBoth()
        level(CoolLevel.VeryHot)
        recordUntil(100_000)
        level(CoolLevel.Hot)
        recordUntil(110_000)
        level(CoolLevel.VeryHot)
        recordUntil(229_000)
        assertTrue(!isChanging, "The count begins anew")
        change { copy(coolChoice = CoolChoice.Off) }
        recordUntil(400_000)
        assertTrue(!isChanging)
        change { copy(coolChoice = CoolChoice.Automatic) }
        recordUntil(519_000)
        assertTrue(!isChanging)
        recordUntil(520_000)
        assertTrue(isChanging)
    }

    @Test
    fun aPhoneThatIsAlreadyCoolerKeepsBothAlthoughTheLevelStays() = stepsTest {
        recordWithBoth()
        level(CoolLevel.VeryHot)
        recordUntil(100_000)
        cool.value = CoolState(CoolLevel.VeryHot, CoolReason.Battery, isReached = false)
        settle()
        recordUntil(300_000)
        assertTrue(!isChanging)
        level(CoolLevel.VeryHot)
        recordUntil(419_000)
        assertTrue(!isChanging, "The count begins anew")
        recordUntil(420_000)
        assertTrue(isChanging)
    }

    @Test
    fun itFollowsAsSoonAsThereIsSpace() = stepsTest {
        recordWithBoth()
        level(CoolLevel.VeryHot)
        repository.free = 399_999_999
        recordUntil(12_000)
        recordUntil(200_000)
        assertTrue(!isChanging)
        repository.free = Long.MAX_VALUE
        recordUntil(206_000)
        recordUntil(206_200)
        assertTrue(isChanging)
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
