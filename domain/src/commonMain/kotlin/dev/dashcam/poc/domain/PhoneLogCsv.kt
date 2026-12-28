package dev.dashcam.poc.domain

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Instant

/** The file format. What is unknown stays empty. */
object PhoneLogCsv {
    private class Column(val name: String, val write: (PhoneLogRow) -> Any?)

    /** A name must never change. New ones belong at the end, for whoever goes by the order. */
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
        Column("app_in_front") { it.isAppInFront?.asNumber() },
        Column("preview") { it.camera.preview?.key },
        Column("pictures") { it.camera.pictures },
        Column("wanted_pictures_per_second") { it.camera.wantedPicturesPerSecond },
        Column("location_interval_ms") { it.locationIntervalMs },
        Column("brightness") { it.phone.brightness },
        Column("brightness_automatic") { it.phone.isBrightnessAutomatic?.asNumber() },
        Column("cool_level") { it.cool?.level?.number },
        Column("cool_reason") { it.cool?.reason?.key },
    )

    fun head(phone: PhoneDescription, setup: RecordingSetup, sizes: StreamSizes): String {
        val lines = listOf(
            "Colmena ${phone.appVersion}: battery and heat log of one recording",
            "Phone: ${phone.model}, ${phone.system}",
            "Chosen: quality ${setup.quality.key}, cameras ${setup.cameraMode.key}, " +
                "clip length ${setup.clipLength.key}, picture rate ${setup.pictureRate.key}, " +
                "cool mode ${setup.coolChoice.key}",
            "Sizes: video ${text(sizes.video)}, preview ${text(sizes.preview)}",
            "Battery, temperature and heat are those of the whole phone. " +
                "Android does not tell an app how much battery it uses itself.",
            "charge_uah and current_ua are as the phone tells them: how exact they are, their unit and the sign of " +
                "current_ua differ between phones. A 0 that never changes can mean that the phone does not tell.",
            "battery_temperature_c is empty outside 0 to 70. heat_headroom is asked for at most every 10 seconds, " +
                "and repeated in between.",
            "app_cpu_ms counts from the start of the app and leaves out the camera and the video encoder.",
            "A clip runs from its first to its last picture; clip_clock_ms is the same by the phone's clock. " +
                "clip_gap_before_ms is the time between two pictures across two clips. If the recording had to begin " +
                "again in between, there is a stop and a start, and the gap is measured by the phone's clock.",
            "rear_only: the phone was very hot, so a recording with both cameras goes on with only the rear one.",
            "From one picture to the next it normally takes about 33 ms at 30 pictures per second, and 67 ms at 15. " +
                "There, one missing picture already counts as a pause over 100 ms, so compare the number of pauses " +
                "only between recordings with the same rate.",
            "app_in_front is 0 behind another app and while the screen is off. preview is hidden when the camera " +
                "delivers it but nobody looks, and off when it is not drawn. pictures counts the recorded ones from the start. " +
                "wanted_pictures_per_second is empty when the camera decides.",
            "cool_level is how hot Colmena takes the phone to be, from 0 to 3, and cool_reason what said so. With " +
                "cool mode automatic, a recording that begins at 2 or 3 uses fewer pictures per second, if the camera can.",
        )
        return lines.joinToString("") { "# ${it.replace(LINE_BREAKS, " ")}\n" } + columns.joinToString(",") { it.name } + "\n"
    }

    fun row(row: PhoneLogRow): String = columns.joinToString(",", postfix = "\n") { it.write(row)?.toString().orEmpty() }

    /**
     * Goes by the names in the file, because other versions have other columns. Leaves out what is no complete row,
     * such as a line that was cut off.
     */
    fun parse(csv: String): List<PhoneLogRow> {
        val table = csv.split('\n').filter { !it.startsWith('#') }
        val names = table.firstOrNull().orEmpty().split(',')
        return table.drop(1).mapNotNull { parseRow(names, it) }
    }

    private fun parseRow(names: List<String>, line: String): PhoneLogRow? {
        val fields = line.split(',')
        if (fields.size != names.size) return null
        val byName = names.zip(fields).toMap()
        fun text(name: String) = byName[name].orEmpty()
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
                brightness = text("brightness").toIntOrNull(),
                isBrightnessAutomatic = flag("brightness_automatic"),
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
            isAppInFront = flag("app_in_front"),
            camera = CameraFigures(
                preview = PreviewUse.entries.find { it.key == text("preview") },
                pictures = text("pictures").toIntOrNull(),
                wantedPicturesPerSecond = text("wanted_pictures_per_second").toIntOrNull(),
            ),
            locationIntervalMs = text("location_interval_ms").toLongOrNull(),
            cool = CoolLevel.entries.find { "${it.number}" == text("cool_level") }?.let { level ->
                CoolState(level, CoolReason.entries.find { it.key == text("cool_reason") })
            },
        )
    }

    private fun text(size: PictureSize?) = size?.let { "${it.width}x${it.height}" } ?: "unknown"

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
