package dev.dashcam.poc.domain

/** What a log says about a whole recording. Null is what the phone did not tell. */
data class PhoneLogSummary(
    val durationMs: Long,
    val batteryFrom: Int?,
    val batteryTo: Int?,
    /** What the phone lost; null while charging, and for a recording too short to tell. */
    val percentPerHour: Double?,
    /** At any time, which makes the battery figures useless. */
    val wasCharging: Boolean,
    val highestTemperature: Float?,
    val averageTemperature: Double?,
    val worstHeat: HeatStatus?,
    /** Between the pictures of two clips; null if there was only one clip, or if none was measured. */
    val longestGapMs: Long?,
    /** False if the app was ended during the recording, or the log turned off. */
    val hasEnd: Boolean,
)

data class LogPoint(val timeMs: Long, val value: Double)

/** Null if there is no row. */
fun List<PhoneLogRow>.summary(): PhoneLogSummary? {
    if (isEmpty()) return null
    val durationMs = last().timeMs - first().timeMs
    val battery = mapNotNull { it.phone.batteryPercent }
    val wasCharging = any {
        it.event == PhoneLogEvent.ChargerOn || it.phone.isCharging == true ||
            it.phone.power != null && it.phone.power != PowerSource.Battery
    }
    val temperatures = temperatures()
    return PhoneLogSummary(
        durationMs = durationMs,
        batteryFrom = battery.firstOrNull(),
        batteryTo = battery.lastOrNull(),
        percentPerHour = if (wasCharging || battery.isEmpty() || durationMs < LEAST_FOR_RATE_MS) {
            null
        } else {
            // Some phones correct the level upwards now and then.
            (battery.first() - battery.last()).coerceAtLeast(0).toDouble() * MS_PER_HOUR / durationMs
        },
        wasCharging = wasCharging,
        highestTemperature = mapNotNull { it.phone.temperature }.maxOrNull(),
        averageTemperature = average(temperatures),
        worstHeat = mapNotNull { it.phone.heat }.maxOrNull(),
        longestGapMs = mapNotNull { it.clip?.gapBeforeMs }.maxOrNull(),
        // The last clip is finished after the end.
        hasEnd = lastOrNull { it.event != PhoneLogEvent.Clip }?.event == PhoneLogEvent.Stop,
    )
}

fun List<PhoneLogRow>.temperatures(): List<LogPoint> =
    mapNotNull { row -> row.phone.temperature?.let { LogPoint(row.timeMs, it.toDouble()) } }

fun List<PhoneLogRow>.batteryLevels(): List<LogPoint> =
    mapNotNull { row -> row.phone.batteryPercent?.let { LogPoint(row.timeMs, it.toDouble()) } }

/** Over time, because many rows can follow each other quickly. */
private fun average(points: List<LogPoint>): Double? {
    if (points.isEmpty()) return null
    val totalMs = points.last().timeMs - points.first().timeMs
    if (totalMs <= 0) return points.first().value
    return points.zipWithNext { a, b -> (a.value + b.value) / 2 * (b.timeMs - a.timeMs) }.sum() / totalMs
}

/** The level comes in whole percent, which says nothing about a shorter time. */
private const val LEAST_FOR_RATE_MS = 10 * 60_000L
private const val MS_PER_HOUR = 3_600_000L
