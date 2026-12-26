package dev.dashcam.poc.data

import android.os.BatteryManager
import android.os.PowerManager
import dev.dashcam.poc.domain.HeatStatus
import dev.dashcam.poc.domain.Measurement
import dev.dashcam.poc.domain.PowerSource
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class PhoneMappingTest {
    @Test
    fun knowsEveryPowerSource() {
        assertEquals(PowerSource.Battery, powerSourceFor(0))
        assertEquals(PowerSource.Mains, powerSourceFor(BatteryManager.BATTERY_PLUGGED_AC))
        assertEquals(PowerSource.Usb, powerSourceFor(BatteryManager.BATTERY_PLUGGED_USB))
        assertEquals(PowerSource.Wireless, powerSourceFor(BatteryManager.BATTERY_PLUGGED_WIRELESS))
        assertEquals(PowerSource.Other, powerSourceFor(BatteryManager.BATTERY_PLUGGED_DOCK))
    }

    @Test
    fun knowsEveryHeatStatus() {
        assertEquals(HeatStatus.None, heatStatusFor(PowerManager.THERMAL_STATUS_NONE))
        assertEquals(HeatStatus.Light, heatStatusFor(PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(HeatStatus.Moderate, heatStatusFor(PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(HeatStatus.Severe, heatStatusFor(PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(HeatStatus.Critical, heatStatusFor(PowerManager.THERMAL_STATUS_CRITICAL))
        assertEquals(HeatStatus.Emergency, heatStatusFor(PowerManager.THERMAL_STATUS_EMERGENCY))
        assertEquals(HeatStatus.Shutdown, heatStatusFor(PowerManager.THERMAL_STATUS_SHUTDOWN))
        assertNull(heatStatusFor(-1))
        assertNull(heatStatusFor(99))
    }

    @Test
    fun aSourceThatFailsDoesNotTouchTheOthers() = runBlocking {
        val calls = mutableListOf<String>()
        fun begin(name: String, send: (String) -> Unit): () -> Unit {
            send(name)
            return { calls += "end $name" }
        }
        // Whatever gets here would end the app.
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = CoroutineExceptionHandler { _, problem -> uncaught += problem }
        val background = CoroutineScope(SupervisorJob() + handler + Dispatchers.IO.limitedParallelism(1))
        val events = flowOfSources(
            background,
            { error("cannot begin") },
            { throw NoSuchMethodError("cannot begin") },
            { begin("a", it) },
            { { error("cannot end") } },
            { { throw NoSuchMethodError("cannot end") } },
            { begin("b", it) },
        )
        assertEquals(listOf("a", "b"), events.take(2).toList())
        background.coroutineContext.job.children.forEach { it.join() }
        assertEquals(listOf("end a", "end b"), calls)
        assertEquals(emptyList(), uncaught)
    }

    @Test
    fun aSourceThatHangsHoldsUpNobody() = runBlocking {
        val hangsUntil = CountDownLatch(1)
        val hasBegun = CountDownLatch(1)
        val hasEnded = CountDownLatch(1)
        val hanging = flowOfSources<String>(CoroutineScope(SupervisorJob() + Dispatchers.IO), {
            hasBegun.countDown()
            hangsUntil.await()
            hasEnded::countDown
        })
        val working = flowOfSources<String>(CoroutineScope(SupervisorJob() + Dispatchers.IO), {
            it("works")
            val end: () -> Unit = {}
            end
        })
        // Not a child of the test, which would otherwise hang too instead of failing.
        val listening = CoroutineScope(Dispatchers.IO).async {
            assertEquals("works", merge(hanging, working).first())
            val job = launch { hanging.collect {} }
            hasBegun.await()
            // Its end must not wait either, or the next recording would not be watched.
            job.cancelAndJoin()
        }
        try {
            withTimeout(5.seconds) { listening.await() }
            assertEquals(1, hasEnded.count)
        } finally {
            hangsUntil.countDown()
        }
        assertTrue(hasEnded.await(5, TimeUnit.SECONDS), "What has begun after all is still ended")
    }

    @Test
    fun anUnlikelyTemperatureIsNone() {
        val expected = mapOf(305 to 30.5f, 0 to 0f, 700 to 70f, 701 to null, -1 to null, -2730 to null, 30_000 to null)
        expected.forEach { (tenths, celsius) -> assertEquals(celsius, batteryTemperatureFor(tenths), "$tenths") }
    }

    @Test
    fun takesOnlySensibleLimitsFromThePhone() {
        val told = mapOf(
            PowerManager.THERMAL_STATUS_LIGHT to 0.7f,
            PowerManager.THERMAL_STATUS_MODERATE to Float.NaN,
            PowerManager.THERMAL_STATUS_SEVERE to 1f,
            99 to 3f,
        )
        assertEquals(mapOf(HeatStatus.Light to 0.7f, HeatStatus.Severe to 1f), headroomLimitsFor(told))
    }

    @Test
    fun asksOnlyOnceInAWhile() {
        var now = 0L
        val answers = mutableListOf(0.5f, null, 0.7f)
        var askedCount = 0
        val reading = SparseReading(intervalMs = 10_000, nowMs = { now }) { answers[askedCount++] }
        fun readAt(ms: Long): Measurement? {
            now = ms
            return reading.read()
        }
        val first = Measurement(0.5f, takenAtMs = 1_000)
        assertEquals(listOf<Measurement?>(first, first), listOf(readAt(1_000), readAt(10_999)))
        assertEquals(listOf<Measurement?>(null, null), listOf(readAt(11_000), readAt(20_000)))
        assertEquals(Measurement(0.7f, takenAtMs = 21_000), readAt(21_000))
        assertEquals(3, askedCount)
    }
}
