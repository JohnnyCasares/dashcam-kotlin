package dev.dashcam.poc.domain

/** What a log says about a whole recording. Null is what the phone did not tell. */
data class PhoneLogSummary(
    val durationMs: Long,
    val batteryFrom: Int?,
    val batteryTo: Int?,
    val batteryUse: BatteryUse?,
    /** At any time, which makes the battery figures useless. */
    val wasCharging: Boolean,
    val highestTemperature: Float?,
    val averageTemperature: Double?,
    val worstHeat: HeatStatus?,
    /** Between the pictures of two clips; null if there was only one clip, or if none was measured. */
    val longestGapMs: Long?,
    /** How long the app was on the screen, and how long not. Null in logs that are older than this. */
    val inFrontMs: Long?,
    val behindMs: Long?,
    /** As recorded, not as wanted. Null if no clip was measured. */
    val picturesPerSecond: Double?,
    /** Null where the camera decides, and in older logs. */
    val wantedPicturesPerSecond: Int?,
    /** The impact test was on for all of it or a part. */
    val testedImpacts: Boolean,
    /** False if the app was ended during the recording, or the log turned off. */
    val hasEnd: Boolean,
)

/** What the phone lost, or why that cannot be told. */
sealed interface BatteryUse {
    /** Android tells the level in whole percent, so the true value lies up to [margin] to either side. */
    data class PerHour(val percent: Double, val margin: Double) : BatteryUse

    data object Charging : BatteryUse

    /** The margin would be larger than most values. */
    data object TooShort : BatteryUse

    /** Without a charger: the phone has corrected itself, so the levels before and after do not fit together. */
    data object LevelRose : BatteryUse
}

data class LogPoint(val timeMs: Long, val value: Double)

/** Null if there is no row. */
fun List<PhoneLogRow>.summary(): PhoneLogSummary? {
    if (isEmpty()) return null
    val recording = untilStop()
    val durationMs = recording.last().timeMs - recording.first().timeMs
    val battery = recording.mapNotNull { it.phone.batteryPercent }
    val wasCharging = recording.any {
        it.event == PhoneLogEvent.ChargerOn || it.phone.isCharging == true ||
            it.phone.power != null && it.phone.power != PowerSource.Battery
    }
    return PhoneLogSummary(
        durationMs = durationMs,
        batteryFrom = battery.firstOrNull(),
        batteryTo = battery.lastOrNull(),
        batteryUse = when {
            battery.isEmpty() -> null
            wasCharging -> BatteryUse.Charging
            durationMs < LEAST_FOR_RATE_MS -> BatteryUse.TooShort
            battery.zipWithNext().any { (before, after) -> after > before } -> BatteryUse.LevelRose
            else -> (durationMs.toDouble() / MS_PER_HOUR).let { hours ->
                BatteryUse.PerHour(percent = (battery.first() - battery.last()) / hours, margin = 1 / hours)
            }
        },
        wasCharging = wasCharging,
        highestTemperature = recording.mapNotNull { it.phone.temperature }.maxOrNull(),
        averageTemperature = average(recording.temperatures()),
        worstHeat = recording.mapNotNull { it.phone.heat }.maxOrNull(),
        // The last clip is finished after the end.
        longestGapMs = mapNotNull { it.clip?.gapBeforeMs }.maxOrNull(),
        inFrontMs = recording.durationWhere(isAppInFront = true),
        behindMs = recording.durationWhere(isAppInFront = false),
        picturesPerSecond = picturesPerSecond(mapNotNull { it.clip }),
        wantedPicturesPerSecond = recording.firstNotNullOfOrNull { it.camera.wantedPicturesPerSecond },
        testedImpacts = recording.any { it.testsImpacts == true },
        hasEnd = recording.last().event == PhoneLogEvent.Stop,
    )
}

/** The log goes on until the video is saved, and the phone can be plugged in meanwhile. */
private fun List<PhoneLogRow>.untilStop(): List<PhoneLogRow> {
    // A log that was turned off and on again has another start.
    val last = indexOfLast { it.event == PhoneLogEvent.Start || it.event == PhoneLogEvent.Stop }
    return if (last >= 0 && this[last].event == PhoneLogEvent.Stop) take(last + 1) else this
}

fun List<PhoneLogRow>.temperatures(): List<LogPoint> =
    untilStop().mapNotNull { row -> row.phone.temperature?.let { LogPoint(row.timeMs, it.toDouble()) } }

fun List<PhoneLogRow>.batteryLevels(): List<LogPoint> =
    untilStop().mapNotNull { row -> row.phone.batteryPercent?.let { LogPoint(row.timeMs, it.toDouble()) } }

/** What a row says holds until the next one. */
private fun List<PhoneLogRow>.durationWhere(isAppInFront: Boolean): Long? {
    if (all { it.isAppInFront == null }) return null
    return zipWithNext { row, next -> if (row.isAppInFront == isAppInFront) next.timeMs - row.timeMs else 0 }.sum()
}

/** A clip runs from its first to its last picture, so it has one picture more than steps. */
private fun picturesPerSecond(clips: List<ClipFigures>): Double? {
    val totalMs = clips.sumOf { it.lengthMs }
    return if (totalMs <= 0) null else clips.sumOf { it.pictures - 1 } * MS_PER_SECOND / totalMs
}

/** Over time, because many rows can follow each other quickly. */
private fun average(points: List<LogPoint>): Double? {
    if (points.isEmpty()) return null
    val totalMs = points.last().timeMs - points.first().timeMs
    if (totalMs <= 0) return points.first().value
    return points.zipWithNext { a, b -> (a.value + b.value) / 2 * (b.timeMs - a.timeMs) }.sum() / totalMs
}

/** From here on the margin is at most 2 % per hour. */
private const val LEAST_FOR_RATE_MS = 30 * 60_000L
private const val MS_PER_HOUR = 3_600_000L
private const val MS_PER_SECOND = 1_000.0
