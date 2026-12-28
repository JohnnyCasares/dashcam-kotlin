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
                brightness = 128,
                isBrightnessAutomatic = false,
            ),
            clip = clipFigures(2, tripId = 0),
            isAppInFront = false,
            camera = CameraFigures(PreviewUse.Hidden, pictures = 1_830, wantedPicturesPerSecond = 15),
            locationIntervalMs = 1_000,
            cool = CoolState(CoolLevel.Hot, CoolReason.Battery),
            testsImpacts = true,
        )
        val empty = PhoneLogRow(start, PhoneLogEvent.Start, 0, null, false, PhoneFigures())
        val cool = empty.copy(cool = CoolState())
        val csv = PhoneLogCsv.head(description, setup, StreamSizes()) + PhoneLogCsv.row(empty) + PhoneLogCsv.row(cool) + PhoneLogCsv.row(full)
        assertEquals(listOf(empty, cool, full), PhoneLogCsv.parse(csv))
        assertTrue("# Phone: Test phone, Android 16\n" in csv)
        val table = csv.lines().filter { it.isNotEmpty() && !it.startsWith("#") }
        assertEquals(4, table.size)
        assertEquals(1, table.map { line -> line.count { it == ',' } }.distinct().size)
    }

    @Test
    fun aLogOfVersion6_2IsReadAsBefore() {
        val rows = PhoneLogCsv.parse(PHONE_LOG_OF_6_2)
        assertEquals(14, rows.size)
        assertEquals(PhoneLogEvent.Start, rows.first().event)
        assertEquals(PhoneFigures(
            batteryPercent = 77,
            chargeMicroampereHours = 10_000,
            currentMicroamperes = 900_000,
            power = PowerSource.Battery,
            isCharging = false,
            temperature = 36.5f,
            heat = HeatStatus.None,
            headroom = 0.43f,
            appProcessorMs = 110_771,
            freeStorageBytes = 5_829_644_288,
            freeMemoryBytes = 1_077_071_872,
            isScreenOn = true,
        ), rows.single { it.event == PhoneLogEvent.Stop }.phone)
        assertEquals(ClipFigures(0, 3, 120_847, 6_801, 6_998, gapBeforeMs = 33, 171, longPauses = 1, longestPauseMs = 123), rows.last().clip)

        val summary = rows.summary()!!
        assertEquals(127_654, summary.durationMs)
        assertEquals(listOf(80, 77), listOf(summary.batteryFrom, summary.batteryTo))
        assertEquals(36.5f, summary.highestTemperature)
        assertEquals(HeatStatus.Moderate, summary.worstHeat)
        assertEquals(46, summary.longestGapMs)
        assertTrue(summary.hasEnd)
        // Nobody asked then.
        assertNull(summary.inFrontMs)
        assertNull(summary.behindMs)
        assertTrue(rows.all { it.isAppInFront == null && it.camera == CameraFigures() && it.phone.brightness == null })
    }

    @Test
    fun columnsAreFoundByTheirNames() {
        val csv = """
            # A comment, with a comma
            event,something_new,time,battery_percent,recorded_ms
            regular,x,2026-12-24T20:12:56.628Z,64,30000
            regular,x,2026-12-24T20:13:26.628Z,63
            regular,x,2026-12-24T20:13:56.628Z,62,90000
        """.trimIndent()
        assertEquals(listOf(64, 62), PhoneLogCsv.parse(csv).map { it.phone.batteryPercent })
        assertTrue(PhoneLogCsv.parse(csv.lines().drop(2).joinToString("\n")).isEmpty(), "Without names nothing is known")
    }

    @Test
    fun theFileSaysHowTheCameraWorked() {
        val sizes = StreamSizes(video = PictureSize(720, 480), preview = PictureSize(640, 480))
        assertTrue("# Sizes: video 720x480, preview 640x480\n" in PhoneLogCsv.head(description, setup, sizes))
        assertTrue("# Sizes: video unknown, preview unknown\n" in PhoneLogCsv.head(description, setup, StreamSizes()))
    }

    @Test
    fun theFileSaysWhatWasChosen() {
        val chosen = RecordingSetup(AppSettings(pictureRate = PictureRate.Low))
        val expected = "# Chosen: quality high, cameras rear, clip length 3m, picture rate low, cool mode automatic\n"
        assertTrue(expected in PhoneLogCsv.head(description, chosen, StreamSizes()))
    }

    @Test
    fun saysHowLongTheAppWasInFrontAndBehind() {
        val rows = listOf(
            row(0.0, event = PhoneLogEvent.Start).copy(isAppInFront = true),
            row(2.0, event = PhoneLogEvent.AppBehind).copy(isAppInFront = false),
            row(2.5).copy(isAppInFront = false),
            row(9.0, event = PhoneLogEvent.AppFront).copy(isAppInFront = true),
            row(10.0, event = PhoneLogEvent.Stop).copy(isAppInFront = true),
            // Not part of the recording any more.
            row(12.0, event = PhoneLogEvent.AppBehind).copy(isAppInFront = false),
        )
        val summary = rows.summary()!!
        assertEquals(3 * 60_000L, summary.inFrontMs)
        assertEquals(7 * 60_000L, summary.behindMs)
        assertEquals(summary.durationMs, summary.inFrontMs!! + summary.behindMs!!)
    }

    @Test
    fun saysHowManyPicturesWereReallyRecorded() {
        fun clip(number: Int, pictures: Int, lengthMs: Long) =
            row(number.toDouble(), event = PhoneLogEvent.Clip, clip = clipFigures(number).copy(pictures = pictures, lengthMs = lengthMs))
        val rows = listOf(row(0.0, event = PhoneLogEvent.Start), clip(1, pictures = 901, lengthMs = 60_000), clip(2, pictures = 151, lengthMs = 10_000))
        assertEquals(15.0, rows.summary()!!.picturesPerSecond!!, absoluteTolerance = 0.001)
        assertNull(rows.take(1).summary()!!.picturesPerSecond)
        assertNull(listOf(rows.first(), clip(1, pictures = 1, lengthMs = 0)).summary()!!.picturesPerSecond)
    }

    @Test
    fun knowsHowManyPicturesWereAskedFor() {
        val start = row(0.0, event = PhoneLogEvent.Start)
        val rows = listOf(start.copy(camera = CameraFigures(wantedPicturesPerSecond = 15)), row(1.0))
        assertEquals(15, rows.summary()!!.wantedPicturesPerSecond)
        assertNull(listOf(start).summary()!!.wantedPicturesPerSecond)
    }

    @Test
    fun aBrokenLineIsLeftOut() {
        val rows = listOf(row(0.0), row(1.0))
        val csv = PhoneLogCsv.head(description, setup, StreamSizes()) + rows.joinToString("", transform = PhoneLogCsv::row)
        val cut = PhoneLogCsv.row(row(2.0)).take(60)
        assertEquals(rows, PhoneLogCsv.parse(csv + cut))
        assertEquals(rows, PhoneLogCsv.parse(csv + "\u0000".repeat(500)))
        assertTrue(PhoneLogCsv.parse("").isEmpty())
    }

    @Test
    fun saysWhatThePhoneLost() {
        val summary = listOf(
            row(0.0, battery = 80, temperature = 30f, event = PhoneLogEvent.Start),
            row(15.0, battery = 76, temperature = 34f, heat = HeatStatus.Moderate),
            row(30.0, battery = 74, temperature = 38f, heat = HeatStatus.Light, event = PhoneLogEvent.Stop),
        ).summary()!!
        assertEquals(30 * 60_000L, summary.durationMs)
        assertEquals(80, summary.batteryFrom)
        assertEquals(74, summary.batteryTo)
        assertEquals(BatteryUse.PerHour(percent = 12.0, margin = 2.0), summary.batteryUse)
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
        assertEquals(BatteryUse.PerHour(percent = 20.0, margin = 2.0), battery.summary()!!.batteryUse)
        val plugged = listOf(row(0.0, battery = 80), row(15.0, power = PowerSource.Usb), row(30.0, battery = 70)).summary()!!
        assertTrue(plugged.wasCharging)
        assertEquals(BatteryUse.Charging, plugged.batteryUse)
        assertEquals(70, plugged.batteryTo)
        // Too short to be seen by any other row.
        assertTrue((battery + row(31.0, event = PhoneLogEvent.ChargerOn)).summary()!!.wasCharging)
    }

    @Test
    fun aShortRecordingHasNoRate() {
        val summary = listOf(row(0.0, battery = 80), row(29.9, battery = 70)).summary()!!
        assertEquals(BatteryUse.TooShort, summary.batteryUse)
        assertEquals(listOf(80, 70), listOf(summary.batteryFrom, summary.batteryTo))
    }

    @Test
    fun theLongerTheRecordingTheSmallerTheMargin() {
        assertEquals(BatteryUse.PerHour(percent = 10.0, margin = 0.5), listOf(row(0.0, battery = 80), row(120.0, battery = 60)).summary()!!.batteryUse)
        assertEquals(BatteryUse.PerHour(percent = 0.0, margin = 1.0), listOf(row(0.0, battery = 80), row(60.0, battery = 80)).summary()!!.batteryUse)
    }

    @Test
    fun aLevelThatRisesTellsNothing() {
        assertEquals(BatteryUse.LevelRose, listOf(row(0.0, battery = 80), row(60.0, battery = 81)).summary()!!.batteryUse)
        val between = listOf(row(0.0, battery = 80), row(30.0, battery = 70), row(31.0, battery = 74), row(60.0, battery = 60))
        assertEquals(BatteryUse.LevelRose, between.summary()!!.batteryUse)
    }

    @Test
    fun whatHappensAfterTheEndIsNotPartOfTheRecording() {
        val recording = listOf(
            row(0.0, battery = 80, event = PhoneLogEvent.Start),
            row(30.0, battery = 70, event = PhoneLogEvent.Stop),
        )
        val afterwards = listOf(
            row(30.1, battery = 70, temperature = 45f, event = PhoneLogEvent.ScreenOff),
            row(30.2, battery = 71, temperature = 45f, event = PhoneLogEvent.ChargerOn, power = PowerSource.Usb),
            row(30.3, battery = 71, temperature = 45f, event = PhoneLogEvent.Heat, power = PowerSource.Usb, heat = HeatStatus.Severe),
            row(30.4, battery = 71, temperature = 45f, event = PhoneLogEvent.Clip, power = PowerSource.Usb, clip = clipFigures(2, gapBeforeMs = 33)),
        )
        val rows = recording + afterwards
        val lastClip = rows.summary()!!
        assertEquals(33, lastClip.longestGapMs)
        assertEquals(recording.summary()!!.copy(longestGapMs = 33, picturesPerSecond = lastClip.picturesPerSecond), lastClip)
        assertEquals(recording.temperatures(), rows.temperatures())
        assertEquals(recording.batteryLevels(), rows.batteryLevels())
    }

    @Test
    fun turningTheLogOffAndOnAgainIsStillOneRecording() {
        val rows = listOf(
            row(0.0, battery = 80, event = PhoneLogEvent.Start),
            row(10.0, battery = 78),
            row(20.0, battery = 75, event = PhoneLogEvent.Start),
            row(40.0, battery = 70, event = PhoneLogEvent.Stop),
            row(40.1, event = PhoneLogEvent.ScreenOff),
        )
        val summary = rows.summary()!!
        assertEquals(40 * 60_000L, summary.durationMs)
        assertEquals(BatteryUse.PerHour(percent = 15.0, margin = 1.5), summary.batteryUse)
        assertTrue(summary.hasEnd)
    }

    @Test
    fun theFileSaysHowFarItsFiguresCanBeTrusted() {
        val head = PhoneLogCsv.head(description, setup, StreamSizes())
        assertTrue("charge_uah" in head.lines().filter { it.startsWith("#") }.joinToString())
        assertTrue("A 0 that never changes can mean that the phone does not tell." in head)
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
        assertNull(summary.batteryUse)
        assertNull(summary.averageTemperature)
        assertNull(summary.worstHeat)
        assertNull(emptyList<PhoneLogRow>().summary())
    }
}
