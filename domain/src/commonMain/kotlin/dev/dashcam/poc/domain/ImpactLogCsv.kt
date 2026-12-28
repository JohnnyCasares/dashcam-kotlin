package dev.dashcam.poc.domain

import kotlin.time.Instant

/** The file format: a table, and below each reaction the values around it, which are lines of another kind. */
object ImpactLogCsv {
    /** A name must never change. New ones belong at the end. */
    private const val COLUMNS =
        "time,event,listened_ms,values,longest_gap_ms,reactions,nearly,highest_g,change_km_h,strong_ms"
    private const val VALUE = "value,"
    private const val NS_PER_MS = 1_000_000

    fun head(phone: PhoneDescription, sensor: AccelerationSensor): String {
        val lines = listOf(
            "Colmena ${phone.appVersion}: impact test of one recording. Only a test: it called no help and protected no video.",
            "Phone: ${phone.model}, ${phone.system}",
            "Sensor: ${sensor.name}, up to ${decimal(sensor.range.toDouble(), 1)} g on each axis, " +
                "asked for $ACCELERATIONS_PER_SECOND values per second",
            "reaction: Colmena would have taken this for a hard impact; the first 1000 in a recording have a line. nearly: at least half of the change of speed; " +
                "there is a line for at most one in 30 seconds and 300 in a recording.",
            "highest_g is the acceleration with gravity. change_km_h and strong_ms are about 150 ms.",
            "listened_ms, values, longest_gap_ms, reactions and nearly count from the start of the recording.",
            "The lines that begin with value belong to the reaction above them: milliseconds from the reaction, and the " +
                "acceleration in g on the axes x, y and z of the phone, with gravity. After 50 reactions in a " +
                "recording, or with 20 MB of these logs, there are none.",
        )
        return lines.joinToString("") { "# ${it.replace(LINE_BREAKS, " ")}\n" } + COLUMNS + "\n"
    }

    fun row(row: ImpactLogRow): String = listOf(
        Instant.fromEpochMilliseconds(row.timeMs),
        row.event.key,
        row.counts.listenedMs,
        row.counts.values,
        row.counts.longestGapMs,
        row.counts.reactions,
        row.counts.nearly,
        row.figures?.let { decimal(it.highest.toDouble(), 2) },
        row.figures?.let { decimal(it.changeOfSpeed.toDouble(), 1) },
        row.figures?.strongMs,
    ).joinToString(",", postfix = "\n") { it?.toString().orEmpty() }

    fun values(values: List<Acceleration>, reactionNs: Long): String = buildString {
        for (value in values) {
            append(VALUE).append((value.timeNs - reactionNs) / NS_PER_MS)
            for (axis in listOf(value.x, value.y, value.z)) append(',').append(decimal(axis.toDouble(), 3))
            append('\n')
        }
    }

    /** Without the values. Leaves out what is no complete row. */
    fun parse(log: String): List<ImpactLogRow> {
        val table = log.lineSequence().filter { !it.startsWith(VALUE) && !it.startsWith('#') && it.isNotEmpty() }.toList()
        val names = table.firstOrNull().orEmpty().split(',')
        return table.drop(1).mapNotNull { parseRow(names, it) }
    }

    private fun parseRow(names: List<String>, line: String): ImpactLogRow? {
        val fields = line.split(',')
        if (fields.size != names.size) return null
        val byName = names.zip(fields).toMap()
        fun text(name: String) = byName[name].orEmpty()
        return ImpactLogRow(
            timeMs = Instant.parseOrNull(text("time"))?.toEpochMilliseconds() ?: return null,
            event = ImpactLogEvent.entries.find { it.key == text("event") } ?: return null,
            counts = ImpactCounts(
                listenedMs = text("listened_ms").toLongOrNull() ?: return null,
                values = text("values").toLongOrNull() ?: return null,
                longestGapMs = text("longest_gap_ms").toLongOrNull() ?: return null,
                reactions = text("reactions").toIntOrNull() ?: return null,
                nearly = text("nearly").toIntOrNull() ?: return null,
            ),
            figures = text("highest_g").toFloatOrNull()?.let { highest ->
                ImpactFigures(
                    highest,
                    changeOfSpeed = text("change_km_h").toFloatOrNull() ?: return null,
                    strongMs = text("strong_ms").toIntOrNull() ?: return null,
                )
            },
        )
    }

    private val LINE_BREAKS = Regex("[\\r\\n]+")
}
