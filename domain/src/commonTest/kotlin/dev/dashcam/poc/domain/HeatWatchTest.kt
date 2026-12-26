package dev.dashcam.poc.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class HeatWatchTest {
    private val session = MutableStateFlow(SessionState(Phase.Ready))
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

        fun heat(status: HeatStatus) {
            phone.figures = phone.figures.copy(heat = status)
            phone.report(PhoneLogEvent.Heat)
            test.runCurrent()
        }
    }

    private fun watchTest(block: Harness.() -> Unit) = runTest { Harness(this).block() }

    @Test
    fun asksOnlyWhileRecordingAndNotTooOften() = watchTest {
        assertNull(watch.state.value)
        for (elapsedMs in 0L..60_000L step 200) record(elapsedMs)
        assertEquals(5, phone.heatCount)
        show(SessionState(Phase.Stopping(StopReason.User, 60_000), currentTripId = TRIP))
        assertEquals(CoolLevel.Normal, level)
        show(SessionState(Phase.Ready))
        assertNull(watch.state.value)
        assertEquals(5, phone.heatCount)
        assertEquals(0, phone.listeners)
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
        phone.figures = phone.figures.copy(heat = HeatStatus.None, temperature = 43.5f)
        record(0)
        assertEquals(CoolLevel.Normal, level)
        record(15_000)
        assertEquals(CoolState(CoolLevel.Hot, CoolReason.Battery), watch.state.value)
    }

    @Test
    fun everyRecordingBeginsAnew() = watchTest {
        record(0)
        heat(HeatStatus.Moderate)
        phone.figures = phone.figures.copy(heat = HeatStatus.None)
        show(SessionState(Phase.Ready))
        record(0, tripId = 2)
        assertEquals(CoolLevel.Normal, level)
    }

    @Test
    fun anErrorChangesNothing() = watchTest {
        record(0)
        heat(HeatStatus.Moderate)
        phone.error = IllegalStateException("no answer")
        record(15_000)
        assertEquals(CoolLevel.Hot, level)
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
        show(SessionState(Phase.Ready))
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
        phone.error = NoSuchMethodError("missing")
        record(15_000)
        assertNull(watch.state.value)
        phone.error = null
        record(30_000)
        assertEquals(1, problems.size)
        show(SessionState(Phase.Ready))
        record(0, tripId = 2)
        assertEquals(CoolLevel.Normal, level)
    }
}
