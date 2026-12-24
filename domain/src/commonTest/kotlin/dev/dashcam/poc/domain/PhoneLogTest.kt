package dev.dashcam.poc.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class PhoneLogTest {
    private val start = Instant.parse("2026-12-23T23:55:00Z").toEpochMilliseconds()
    private val setup = RecordingSetup(AppSettings())
    private val description = PhoneDescription("Test\nphone", "Android 16", "6.2")

    private fun row(
        minutes: Double,
        battery: Int? = 80,
        temperature: Float? = 30f,
        event: PhoneLogEvent = PhoneLogEvent.Regular,
        power: PowerSource? = PowerSource.Battery,
        heat: HeatStatus? = HeatStatus.None,
        clip: ClipFigures? = null,
    ) = PhoneLogRow(
        timeMs = start + (minutes * 60_000).toLong(),
        event = event,
        recordedMs = (minutes * 60_000).toLong(),
        sound = Sound.On,
        logsTrip = false,
        phone = PhoneFigures(batteryPercent = battery, temperature = temperature, power = power, heat = heat),
        clip = clip,
    )

    @Test
    fun theFileKeepsEverything() {
        val full = PhoneLogRow(
            timeMs = start + 7,
            event = PhoneLogEvent.Clip,
            recordedMs = 60_000,
            sound = Sound.Unavailable,
            logsTrip = true,
            phone = PhoneFigures(
                batteryPercent = 81,
                chargeMicroampereHours = 3_200_000,
                currentMicroamperes = -812_000,
                power = PowerSource.Wireless,
                isCharging = false,
                temperature = -0.5f,
                heat = HeatStatus.Severe,
                headroom = 1.05f,
                appProcessorMs = 12_345,
                freeStorageBytes = 5_000_000_000,
                freeMemoryBytes = 2_000_000_000,
                isScreenOn = true,
            ),
            clip = clipFigures(2, tripId = 0),
        )
        val empty = PhoneLogRow(start, PhoneLogEvent.Start, 0, null, false, PhoneFigures())
        val csv = PhoneLogCsv.head(description, setup) + PhoneLogCsv.row(empty) + PhoneLogCsv.row(full)
        assertEquals(listOf(empty, full), PhoneLogCsv.parse(csv))
        assertTrue("# Phone: Test phone, Android 16\n" in csv)
        val table = csv.lines().filter { it.isNotEmpty() && !it.startsWith("#") }
        assertEquals(3, table.size)
        assertEquals(1, table.map { line -> line.count { it == ',' } }.distinct().size)
    }

    @Test
    fun aBrokenLineIsLeftOut() {
        val rows = listOf(row(0.0), row(1.0))
        val csv = PhoneLogCsv.head(description, setup) + rows.joinToString("", transform = PhoneLogCsv::row)
        val cut = PhoneLogCsv.row(row(2.0)).take(60)
        assertEquals(rows, PhoneLogCsv.parse(csv + cut))
        assertEquals(rows, PhoneLogCsv.parse(csv + "\u0000".repeat(500)))
        assertTrue(PhoneLogCsv.parse("").isEmpty())
    }

    @Test
    fun saysWhatThePhoneLost() {
        val summary = listOf(
            row(0.0, battery = 80, temperature = 30f, event = PhoneLogEvent.Start),
            row(10.0, battery = 76, temperature = 34f, heat = HeatStatus.Moderate),
            row(20.0, battery = 74, temperature = 38f, heat = HeatStatus.Light, event = PhoneLogEvent.Stop),
        ).summary()!!
        assertEquals(20 * 60_000L, summary.durationMs)
        assertEquals(80, summary.batteryFrom)
        assertEquals(74, summary.batteryTo)
        assertEquals(18.0, summary.percentPerHour!!, absoluteTolerance = 0.001)
        assertFalse(summary.wasCharging)
        assertEquals(38f, summary.highestTemperature)
        assertEquals(34.0, summary.averageTemperature!!, absoluteTolerance = 0.001)
        assertEquals(HeatStatus.Moderate, summary.worstHeat)
        assertNull(summary.longestGapMs)
        assertTrue(summary.hasEnd)
    }

    @Test
    fun chargingAtAnyTimeSpoilsTheBatteryFigures() {
        val battery = listOf(row(0.0, battery = 80), row(30.0, battery = 70))
        assertEquals(20.0, battery.summary()!!.percentPerHour)
        val plugged = listOf(row(0.0, battery = 80), row(15.0, power = PowerSource.Usb), row(30.0, battery = 70)).summary()!!
        assertTrue(plugged.wasCharging)
        assertNull(plugged.percentPerHour)
        assertEquals(70, plugged.batteryTo)
        // Too short to be seen by any other row.
        assertTrue((battery + row(31.0, event = PhoneLogEvent.ChargerOn)).summary()!!.wasCharging)
    }

    @Test
    fun aShortRecordingHasNoRate() {
        assertNull(listOf(row(0.0, battery = 80), row(9.9, battery = 79)).summary()!!.percentPerHour)
        assertEquals(0.0, listOf(row(0.0, battery = 80), row(12.0, battery = 81)).summary()!!.percentPerHour)
    }

    @Test
    fun theAverageGoesByTimeAndNotByRows() {
        val rows = listOf(row(0.0, temperature = 40f)) + (1..50).map { row(it / 1_000.0, temperature = 40f) } +
            listOf(row(0.051, temperature = 20f), row(60.0, temperature = 20f))
        assertEquals(20.0, rows.summary()!!.averageTemperature!!, absoluteTolerance = 0.1)
        assertEquals(40.0, listOf(row(0.0, temperature = 40f)).summary()!!.averageTemperature)
    }

    @Test
    fun knowsTheLongestGapAndWhetherTheLogIsWhole() {
        val rows = listOf(
            row(0.0, event = PhoneLogEvent.Start),
            row(1.0, event = PhoneLogEvent.Clip, clip = clipFigures(1)),
            row(2.0, event = PhoneLogEvent.Clip, clip = clipFigures(2, gapBeforeMs = 41)),
            row(3.0, event = PhoneLogEvent.Clip, clip = clipFigures(3, gapBeforeMs = 33)),
        )
        assertEquals(41, rows.summary()!!.longestGapMs)
        assertFalse(rows.summary()!!.hasEnd)
        val ended = rows + row(3.1, event = PhoneLogEvent.Stop) + row(3.2, event = PhoneLogEvent.Clip, clip = clipFigures(4))
        assertTrue(ended.summary()!!.hasEnd)
        assertFalse((ended + row(4.0, event = PhoneLogEvent.Start)).summary()!!.hasEnd)
    }

    @Test
    fun aPhoneThatTellsNothingIsNoError() {
        val summary = listOf(row(0.0, null, null, power = null, heat = null), row(20.0, null, null, power = null, heat = null)).summary()!!
        assertNull(summary.batteryFrom)
        assertNull(summary.percentPerHour)
        assertNull(summary.averageTemperature)
        assertNull(summary.worstHeat)
        assertNull(emptyList<PhoneLogRow>().summary())
    }
}
