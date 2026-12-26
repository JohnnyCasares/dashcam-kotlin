package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.BatteryUse
import dev.dashcam.poc.domain.CoolLevel
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

class FormatTest {
    private fun ms(hours: Int = 0, minutes: Int = 0, seconds: Int = 0) =
        ((hours * 60L + minutes) * 60 + seconds) * 1_000

    @Test
    fun hourAndMinuteHaveTwoDigits() {
        val zone = UtcOffset(hours = 1).asTimeZone()
        assertEquals("01:05", formatHourAndMinute(ms(minutes = 5, seconds = 59), zone))
        assertEquals("14:05", formatHourAndMinute(ms(hours = 13, minutes = 5), zone))
    }

    @Test
    fun timerAlwaysShowsHours() {
        assertEquals("00:00:00", formatTimer(0))
        assertEquals("00:00:00", formatTimer(999))
        assertEquals("00:59:59", formatTimer(ms(minutes = 59, seconds = 59)))
        assertEquals("01:02:03", formatTimer(ms(1, 2, 3)))
        assertEquals("25:00:01", formatTimer(ms(25, 0, 1)))
    }

    @Test
    fun durationShowsHoursOnlyWhenNeeded() {
        assertEquals("00:00", formatDuration(0))
        assertEquals("12:34", formatDuration(ms(minutes = 12, seconds = 34)))
        assertEquals("59:59", formatDuration(ms(minutes = 59, seconds = 59)))
        assertEquals("1:00:00", formatDuration(ms(hours = 1)))
        assertEquals("25:00:01", formatDuration(ms(25, 0, 1)))
    }

    @Test
    fun approximateDurationIsRoundedDownToMinutes() {
        assertEquals("0 min", formatApproximateDuration(ms(seconds = 59)))
        assertEquals("50 min", formatApproximateDuration(ms(minutes = 50)))
        assertEquals("4 h", formatApproximateDuration(ms(hours = 4, seconds = 30)))
        assertEquals("4 h 50 min", formatApproximateDuration(ms(4, 50, 59)))
        assertEquals("120 h 1 min", formatApproximateDuration(ms(120, 1)))
    }

    @Test
    fun sizeUsesDecimalUnits() {
        assertEquals("0 KB", formatSize(0))
        assertEquals("1 KB", formatSize(1))
        assertEquals("12 KB", formatSize(12_000))
        assertEquals("1 MB", formatSize(1_000_000))
        assertEquals("940 MB", formatSize(940_500_000))
        assertEquals("1.0 GB", formatSize(1_000_000_000))
        assertEquals("4.6 GB", formatSize(4_650_000_000))
    }

    @Test
    fun dateIsShownInTheGivenTimeZone() {
        val epochMs = 1_798_000_000_123
        assertEquals("23 Dec 2026, 04:26", formatDate(epochMs, TimeZone.UTC))
        assertEquals("22 Dec 2026, 23:26", formatDate(epochMs, UtcOffset(hours = -5).asTimeZone()))
        assertEquals("1 Jan 1970, 00:00", formatDate(0, TimeZone.UTC))
    }

    @Test
    fun distancesAndSpeedsFollowTheRoadSigns() {
        assertEquals("0 m", formatDistance(0.0, usesMiles = false))
        assertEquals("999 m", formatDistance(999.9, usesMiles = false))
        assertEquals("1.0 km", formatDistance(1_000.0, usesMiles = false))
        assertEquals("123.4 km", formatDistance(123_456.0, usesMiles = false))
        assertEquals("0.5 mi", formatDistance(850.0, usesMiles = true))
        assertEquals("10.0 mi", formatDistance(16_100.0, usesMiles = true))
        assertEquals("72 km/h", formatSpeed(20.0, usesMiles = false))
        assertEquals("45 mph", formatSpeed(20.0, usesMiles = true))
        assertEquals(listOf(true, true, false, false), listOf("US", "gb", "DE", "").map(::usesMiles))
    }

    @Test
    fun zoom() {
        val expected = mapOf(1f to "1", 0.6f to "0.6", 2.3f to "2.3", 2.4f to "2.4", 2.99f to "2.9", 10f to "10")
        assertEquals(expected.values.toList(), expected.keys.map(::formatZoom))
    }

    @Test
    fun temperaturesAreInTheUnitOfTheCountry() {
        assertEquals("38 °C", formatTemperature(38.4, usesFahrenheit("DE")))
        assertEquals("101 °F", formatTemperature(38.4, usesFahrenheit("us")))
    }

    @Test
    fun aChartNeverMakesASmallChangeLookLarge() {
        assertEquals(76..86, chartRange(listOf(80.0, 81.0), leastSpan = 10))
        assertEquals(30..40, chartRange(listOf(30.4, 39.1), leastSpan = 4))
        assertEquals(28..32, chartRange(listOf(30.0), leastSpan = 4))
    }

    @Test
    fun aChartOfTheBatteryEndsWhereTheBatteryDoes() {
        fun range(vararg levels: Double) = chartRange(levels.toList(), leastSpan = 10, limits = 0..100)
        assertEquals(90..100, range(100.0, 98.0))
        assertEquals(0..10, range(2.0, 0.0))
        assertEquals(76..86, range(80.0, 81.0))
        assertEquals(0..100, range(0.0, 100.0))
    }

    @Test
    fun withoutAStepOnlyTheHeatIsTold() {
        assertEquals(
            listOf(null, "Phone is warm", "Phone is hot", "Phone is very hot. If you can stop: out of the sun, unplug it, darker screen"),
            CoolLevel.entries.map { Strings.heat(it, rate = null) },
        )
    }

    @Test
    fun theNormalGapFollowsThePicturesPerSecond() {
        assertEquals("30.0", formatRate(29.97))
        assertEquals("14.9", formatRate(14.93))
        assertEquals(
            "A gap of about 67 ms is normal: the time from one picture to the next.",
            Strings.normalGap(picturesPerSecond = 15.0),
        )
    }

    @Test
    fun batteryUseIsNotMoreExactThanTheLevel() {
        assertEquals("12 ± 2 % per hour", Strings.percentPerHour(BatteryUse.PerHour(percent = 12.0, margin = 2.0)))
        // 1.33 ± 1.33 reaches from 0 to 2.67.
        assertEquals("1 ± 2 % per hour", Strings.percentPerHour(BatteryUse.PerHour(percent = 4 / 3.0, margin = 4 / 3.0)))
        assertEquals("10 ± 1 % per hour", Strings.percentPerHour(BatteryUse.PerHour(percent = 10.0, margin = 0.5)))
    }
}
