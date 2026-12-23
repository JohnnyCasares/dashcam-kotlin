package dev.dashcam.poc.presentation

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

/** "17:42:08" */
fun formatTime(epochMs: Long, timeZone: TimeZone = TimeZoneContext.System.currentTimeZone()): String =
    timeFormat.format(Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(timeZone))

/** "2" or "2.4"; rounded down, so that a value below a preset never looks like it. */
fun formatZoom(ratio: Float): String {
    val tenths = (ratio * 10 + ZOOM_TOLERANCE).toInt()
    return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
}

/** 2.3f is stored as slightly less than 2.3. */
private const val ZOOM_TOLERANCE = 0.001f

private fun twoDigits(value: Long) = value.toString().padStart(2, '0')
