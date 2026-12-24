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
}
