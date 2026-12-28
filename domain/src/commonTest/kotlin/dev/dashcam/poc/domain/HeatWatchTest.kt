package dev.dashcam.poc.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class HeatWatchTest {
    private val session = MutableStateFlow(SessionState(Phase.CameraOff))
    private val phone = FakePhoneMonitor()
    private val problems = mutableListOf<Throwable>()

    private inner class Harness(private val test: TestScope) {
        val watch = HeatWatch(session, phone, test.backgroundScope, problems::add).also { test.runCurrent() }
        val level get() = watch.state.value?.level

        fun show(state: SessionState) {
            session.value = state
            test.runCurrent()
        }

        fun record(elapsedMs: Long, tripId: Long = TRIP) {
            phone.now = elapsedMs
            show(SessionState(Phase.Recording(elapsedMs, Sound.On, continuesInBackground = true), currentTripId = tripId))
        }

        fun pass(ms: Long) {
            phone.now += ms
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        fun heat(status: HeatStatus) {
            phone.figures = phone.figures.copy(heat = status)
            phone.report(PhoneLogEvent.Heat)
            test.runCurrent()
        }
    }

    private fun watchTest(block: Harness.() -> Unit) = runTest { Harness(this).block() }

    @Test
    fun whileRecordingItGoesByTheRecordingAndAsksNotTooOften() = watchTest {
        assertNull(watch.state.value)
        for (elapsedMs in 0L..60_000L step 200) record(elapsedMs)
        assertEquals(5, phone.heatCount)
        pass(60_000)
        assertEquals(5, phone.heatCount, "No timer of its own")
    }

    @Test
    fun beforeARecordingItAsksAtOnceAndThenRegularly() = watchTest {
        pass(60_000)
        assertEquals(0, phone.heatCount)
        phone.figures = phone.figures.copy(temperature = 44f)
        show(SessionState(Phase.Opening))
        assertEquals(CoolLevel.Hot, level)
        show(SessionState(Phase.Ready))
        assertEquals(1, phone.heatCount)
        pass(45_000)
        assertEquals(4, phone.heatCount)
        listOf(Phase.CameraOff, Phase.Failed(CameraProblem.InUse)).forEach { off ->
            show(SessionState(off))
            assertNull(watch.state.value)
            assertEquals(0, phone.listeners)
            val before = phone.heatCount
            pass(60_000)
            assertEquals(before, phone.heatCount)
            show(SessionState(Phase.Opening))
        }
    }

    /** Otherwise the camera would be opened differently after every recording. */
    @Test
    fun whatItKnowsOutlivesARecording() = watchTest {
        show(SessionState(Phase.Ready))
        heat(HeatStatus.Moderate)
        record(0)
        phone.figures = phone.figures.copy(heat = HeatStatus.None)
        record(15_000)
        show(SessionState(Phase.Stopping(StopReason.User, 16_000), currentTripId = TRIP))
        show(SessionState(Phase.Ready))
        assertEquals(CoolLevel.Hot, level)
        repeat(20) { pass(15_000) }
        assertEquals(CoolLevel.Warm, level)
    }

    @Test
    fun aHeatWarningIsNotWaitedFor() = watchTest {
        record(0)
        heat(HeatStatus.Severe)
        assertEquals(CoolState(CoolLevel.VeryHot, CoolReason.Status), watch.state.value)
        phone.report(PhoneLogEvent.ScreenOff)
        record(1_000)
        assertEquals(2, phone.heatCount)
    }

    @Test
    fun theBatteryIsEnoughForAPhoneThatWarnsOfNothing() = watchTest {
        phone.figures = phone.figures.copy(heat = HeatStatus.None)
        record(0)
        phone.figures = phone.figures.copy(temperature = 43.5f)
        phone.report(PhoneLogEvent.Heat)
        record(1_000)
        assertEquals(CoolLevel.Normal, level)
        record(15_000)
        assertEquals(CoolState(CoolLevel.Hot, CoolReason.Battery), watch.state.value)
    }

    @Test
    fun everyUseOfTheCameraBeginsAnew() = watchTest {
        record(0)
        heat(HeatStatus.Moderate)
        phone.figures = phone.figures.copy(heat = HeatStatus.None)
        show(SessionState(Phase.CameraOff))
        record(0, tripId = 2)
        assertEquals(CoolLevel.Normal, level)
    }

    @Test
    fun anErrorChangesNothing() = watchTest {
        record(0)
        heat(HeatStatus.Moderate)
        phone.error = IllegalStateException("no answer")
        record(15_000)
        assertEquals(CoolState(CoolLevel.Hot, CoolReason.Status, isReached = false), watch.state.value)
        phone.error = null
        heat(HeatStatus.Severe)
        assertEquals(CoolLevel.VeryHot, level)
        assertEquals(1, problems.size)
    }

    @Test
    fun aPhoneThatNoLongerAnswersIsNotCalledHotForGood() = watchTest {
        record(0)
        heat(HeatStatus.Severe)
        assertEquals(CoolLevel.VeryHot, level)
        phone.answersAboutHeat = false
        record(15_000)
        assertNull(watch.state.value)
        show(SessionState(Phase.CameraOff))
        record(0, tripId = 2)
        assertNull(watch.state.value)
        phone.answersAboutHeat = true
        record(15_000, tripId = 2)
        assertEquals(CoolLevel.VeryHot, level)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun aSeriousErrorEndsOnlyThisWatch() = watchTest {
        record(0)
        heat(HeatStatus.Moderate)
        phone.error = NoSuchMethodError("missing")
        record(15_000)
        phone.error = null
        record(30_000)
        assertEquals(1, problems.size)
        assertEquals(CoolLevel.Hot, level)
        show(SessionState(Phase.CameraOff))
        phone.figures = phone.figures.copy(heat = HeatStatus.None)
        record(0, tripId = 2)
        assertEquals(CoolLevel.Normal, level)
    }
}
