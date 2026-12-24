package dev.dashcam.poc.domain

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Instant

/** The file format. What is unknown stays empty. */
object PhoneLogCsv {
    private class Column(val name: String, val write: (PhoneLogRow) -> Any?)

    /** The order is that of the stored files, so new ones belong at the end. */
    private val columns = listOf(
        Column("time") { Instant.fromEpochMilliseconds(it.timeMs) },
        Column("event") { it.event.key },
        Column("recorded_ms") { it.recordedMs },
        Column("battery_percent") { it.phone.batteryPercent },
        Column("charge_uah") { it.phone.chargeMicroampereHours },
        Column("current_ua") { it.phone.currentMicroamperes },
        Column("power") { it.phone.power?.key },
        Column("charging") { it.phone.isCharging?.asNumber() },
        Column("battery_temperature_c") { it.phone.temperature?.let { value -> decimal(value, digits = 1) } },
        Column("heat_status") { it.phone.heat?.key },
        Column("heat_headroom") { it.phone.headroom?.let { value -> decimal(value, digits = 2) } },
        Column("app_cpu_ms") { it.phone.appProcessorMs },
        Column("free_storage_bytes") { it.phone.freeStorageBytes },
        Column("free_memory_bytes") { it.phone.freeMemoryBytes },
        Column("screen_on") { it.phone.isScreenOn?.asNumber() },
        Column("sound") { it.sound?.name?.lowercase() },
        Column("trip_log") { it.logsTrip.asNumber() },
        Column("clip") { it.clip?.number },
        Column("clip_start_ms") { it.clip?.startMs },
        Column("clip_length_ms") { it.clip?.lengthMs },
        Column("clip_clock_ms") { it.clip?.clockMs },
        Column("clip_gap_before_ms") { it.clip?.gapBeforeMs },
        Column("clip_pictures") { it.clip?.pictures },
        Column("clip_pauses_over_100_ms") { it.clip?.longPauses },
        Column("clip_longest_pause_ms") { it.clip?.longestPauseMs },
    )

    fun head(phone: PhoneDescription, setup: RecordingSetup): String {
        val lines = listOf(
            "Colmena ${phone.appVersion}: battery and heat log of one recording",
            "Phone: ${phone.model}, ${phone.system}",
            "Chosen: quality ${setup.quality.key}, cameras ${setup.cameraMode.key}, clip length ${setup.clipLength.key}",
            "Battery, temperature and heat are those of the whole phone. " +
                "Android does not tell an app how much battery it uses itself.",
            "charge_uah and current_ua are as the phone tells them: how exact they are, their unit and the sign of " +
                "current_ua differ between phones. A 0 that never changes can mean that the phone does not tell.",
            "app_cpu_ms counts from the start of the app and leaves out the camera and the video encoder.",
            "A clip runs from its first to its last picture; clip_clock_ms is the same by the phone's clock. " +
                "clip_gap_before_ms is the time between two pictures across two clips.",
        )
        return lines.joinToString("") { "# ${it.replace(LINE_BREAKS, " ")}\n" } + columns.joinToString(",") { it.name } + "\n"
    }

    fun row(row: PhoneLogRow): String = columns.joinToString(",", postfix = "\n") { it.write(row)?.toString().orEmpty() }

    /** Leaves out what is no complete row, such as a line that was cut off. */
    fun parse(csv: String): List<PhoneLogRow> = csv.split('\n').mapNotNull(::parseRow)

    private fun parseRow(line: String): PhoneLogRow? {
        val fields = line.split(',')
        if (fields.size != columns.size) return null
        val byName = columns.indices.associate { columns[it].name to fields[it] }
        fun text(name: String) = byName.getValue(name)
        fun flag(name: String) = text(name).toIntOrNull()?.let { it != 0 }
        return PhoneLogRow(
            timeMs = Instant.parseOrNull(text("time"))?.toEpochMilliseconds() ?: return null,
            event = PhoneLogEvent.entries.find { it.key == text("event") } ?: return null,
            recordedMs = text("recorded_ms").toLongOrNull() ?: return null,
            sound = Sound.entries.find { it.name.lowercase() == text("sound") },
            logsTrip = flag("trip_log") == true,
            phone = PhoneFigures(
                batteryPercent = text("battery_percent").toIntOrNull(),
                chargeMicroampereHours = text("charge_uah").toIntOrNull(),
                currentMicroamperes = text("current_ua").toIntOrNull(),
                power = PowerSource.entries.find { it.key == text("power") },
                isCharging = flag("charging"),
                temperature = text("battery_temperature_c").toFloatOrNull(),
                heat = HeatStatus.entries.find { it.key == text("heat_status") },
                headroom = text("heat_headroom").toFloatOrNull(),
                appProcessorMs = text("app_cpu_ms").toLongOrNull(),
                freeStorageBytes = text("free_storage_bytes").toLongOrNull(),
                freeMemoryBytes = text("free_memory_bytes").toLongOrNull(),
                isScreenOn = flag("screen_on"),
            ),
            clip = text("clip").toIntOrNull()?.let { number ->
                ClipFigures(
                    // The file belongs to one trip, and the page needs no more.
                    tripId = 0,
                    number = number,
                    startMs = text("clip_start_ms").toLongOrNull() ?: return null,
                    lengthMs = text("clip_length_ms").toLongOrNull() ?: return null,
                    clockMs = text("clip_clock_ms").toLongOrNull() ?: return null,
                    gapBeforeMs = text("clip_gap_before_ms").toLongOrNull(),
                    pictures = text("clip_pictures").toIntOrNull() ?: return null,
                    longPauses = text("clip_pauses_over_100_ms").toIntOrNull() ?: return null,
                    longestPauseMs = text("clip_longest_pause_ms").toLongOrNull() ?: return null,
                )
            },
        )
    }

    private fun Boolean.asNumber() = if (this) 1 else 0

    private fun decimal(value: Float, digits: Int): String {
        val factor = if (digits == 1) 10 else 100
        val rounded = (value * factor).roundToInt()
        val sign = if (rounded < 0) "-" else ""
        val whole = abs(rounded)
        return "$sign${whole / factor}.${(whole % factor).toString().padStart(digits, '0')}"
    }

    private val LINE_BREAKS = Regex("[\\r\\n]+")
}
