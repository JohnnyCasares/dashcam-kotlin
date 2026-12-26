package dev.dashcam.poc.data

import android.os.BatteryManager
import android.os.PowerManager
import dev.dashcam.poc.domain.HeatStatus
import dev.dashcam.poc.domain.PowerSource
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
        val events = flowOfSources(
            { error("cannot begin") },
            { begin("a", it) },
            { { error("cannot end") } },
            { begin("b", it) },
        )
        assertEquals(listOf("a", "b"), events.take(2).toList())
        assertEquals(listOf("end a", "end b"), calls)
    }

    @Test
    fun anUnlikelyTemperatureIsNone() {
        val expected = mapOf(305 to 30.5f, 0 to 0f, 700 to 70f, 701 to null, -1 to null, -2730 to null, 30_000 to null)
        expected.forEach { (tenths, celsius) -> assertEquals(celsius, batteryTemperatureFor(tenths), "$tenths") }
    }

    @Test
    fun asksOnlyOnceInAWhile() {
        var now = 0L
        val answers = mutableListOf(0.5f, null, 0.7f)
        var askedCount = 0
        val reading = SparseReading(intervalMs = 10_000, nowMs = { now }) { answers[askedCount++] }
        fun readAt(ms: Long): Float? {
            now = ms
            return reading.read()
        }
        assertEquals(listOf<Float?>(0.5f, 0.5f), listOf(readAt(0), readAt(9_999)))
        assertEquals(listOf<Float?>(null, null), listOf(readAt(10_000), readAt(19_000)))
        assertEquals(0.7f, readAt(20_000))
        assertEquals(3, askedCount)
    }
}
