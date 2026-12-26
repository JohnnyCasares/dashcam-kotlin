package dev.dashcam.poc.presentation

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.format.Padding
import kotlinx.datetime.format.char
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

private const val KB = 1_000L
private const val MB = 1_000 * KB
private const val GB = 1_000 * MB

private val dateFormat = LocalDateTime.Format {
    day(Padding.NONE)
    char(' ')
    monthName(MonthNames.ENGLISH_ABBREVIATED)
    char(' ')
    year()
    chars(", ")
    hour()
    char(':')
    minute()
}

private val hourAndMinuteFormat = LocalDateTime.Format {
    hour()
    char(':')
    minute()
}

private val timeFormat = LocalDateTime.Format {
    hour()
    char(':')
    minute()
    char(':')
    second()
}

/** "00:12:34"; hours keep counting past a day. */
fun formatTimer(ms: Long): String {
    val seconds = ms / 1_000
    return "${twoDigits(seconds / 3_600)}:${twoDigits(seconds / 60 % 60)}:${twoDigits(seconds % 60)}"
}

/** "12:34", or "1:02:03" from an hour upwards. */
fun formatDuration(ms: Long): String {
    val seconds = ms / 1_000
    val hours = seconds / 3_600
    val minutesAndSeconds = "${twoDigits(seconds / 60 % 60)}:${twoDigits(seconds % 60)}"
    return if (hours > 0) "$hours:$minutesAndSeconds" else minutesAndSeconds
}

/** "4 h 50 min", "4 h" or "50 min", rounded down. */
fun formatApproximateDuration(ms: Long): String {
    val minutes = ms / 60_000
    val hours = minutes / 60
    return when {
        hours == 0L -> "$minutes min"
        minutes % 60 == 0L -> "$hours h"
        else -> "$hours h ${minutes % 60} min"
    }
}

/** Decimal units, as Android's own settings show them: "12 KB", "940 MB", "4.6 GB". */
fun formatSize(bytes: Long): String = when {
    bytes < MB -> "${(bytes + KB - 1) / KB} KB"
    bytes < GB -> "${bytes / MB} MB"
    else -> {
        val tenths = bytes / (GB / 10)
        "${tenths / 10}.${tenths % 10} GB"
    }
}

/** "22 Dec 2026, 17:42" */
fun formatDate(epochMs: Long, timeZone: TimeZone = TimeZoneContext.System.currentTimeZone()): String =
    dateFormat.format(Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(timeZone))

/** "17:42" */
fun formatHourAndMinute(epochMs: Long, timeZone: TimeZone = TimeZoneContext.System.currentTimeZone()): String =
    hourAndMinuteFormat.format(Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(timeZone))

/** "17:42:08" */
fun formatTime(epochMs: Long, timeZone: TimeZone = TimeZoneContext.System.currentTimeZone()): String =
    timeFormat.format(Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(timeZone))

/** "2" or "2.4"; rounded down, so that a value below a preset never looks like it. */
fun formatZoom(ratio: Float): String {
    val tenths = (ratio * 10 + ZOOM_TOLERANCE).toInt()
    return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
}

/** Where road signs do. [region]: two letters, as in "US". */
fun usesMiles(region: String): Boolean = region.uppercase() in setOf("US", "GB", "LR", "MM")

/** "850 m" and "12.3 km", or "0.5 mi". */
fun formatDistance(meters: Double, usesMiles: Boolean): String = when {
    usesMiles -> "${oneDecimal(meters / METERS_PER_MILE)} mi"
    meters < 1_000 -> "${meters.toInt()} m"
    else -> "${oneDecimal(meters / 1_000)} km"
}

/** "72 km/h" or "45 mph". */
fun formatSpeed(metersPerSecond: Double, usesMiles: Boolean): String = if (usesMiles) {
    "${(metersPerSecond * SECONDS_PER_HOUR / METERS_PER_MILE).roundToInt()} mph"
} else {
    "${(metersPerSecond * SECONDS_PER_HOUR / 1_000).roundToInt()} km/h"
}

/** Where people do. [region]: two letters, as in "US". */
fun usesFahrenheit(region: String): Boolean =
    region.uppercase() in setOf("US", "BS", "BZ", "FM", "KY", "LR", "MH", "PW")

fun temperatureUnit(usesFahrenheit: Boolean): String = if (usesFahrenheit) "°F" else "°C"

fun temperatureIn(celsius: Double, usesFahrenheit: Boolean): Double =
    if (usesFahrenheit) celsius * 9 / 5 + 32 else celsius

/** "38 °C" or "100 °F". */
fun formatTemperature(celsius: Double, usesFahrenheit: Boolean): String =
    "${temperatureIn(celsius, usesFahrenheit).roundToInt()} ${temperatureUnit(usesFahrenheit)}"

/** Whole numbers around all [values], at least [leastSpan] apart, and within the [limits] of what is possible. */
fun chartRange(values: List<Double>, leastSpan: Int, limits: IntRange? = null): IntRange {
    val lowest = floor(values.min()).toInt()
    val highest = ceil(values.max()).toInt()
    val missing = (leastSpan - (highest - lowest)).coerceAtLeast(0)
    val range = lowest - missing / 2..highest + (missing + 1) / 2
    val shift = when {
        limits == null -> 0
        range.first < limits.first -> limits.first - range.first
        range.last > limits.last -> limits.last - range.last
        else -> 0
    }
    return range.first + shift..range.last + shift
}

/** Rounded, because 29.97 is what a camera calls 30. */
fun formatRate(perSecond: Double): String = oneDecimal(perSecond + 0.05)

/** Rounded down. */
private fun oneDecimal(value: Double): String {
    val tenths = (value * 10).toLong()
    return "${tenths / 10}.${tenths % 10}"
}

private const val METERS_PER_MILE = 1_609.344
private const val SECONDS_PER_HOUR = 3_600

/** 2.3f is stored as slightly less than 2.3. */
private const val ZOOM_TOLERANCE = 0.001f

private fun twoDigits(value: Long) = value.toString().padStart(2, '0')
