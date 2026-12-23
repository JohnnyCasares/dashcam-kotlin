package dev.dashcam.poc.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * What a file name says. The local time in it is for people browsing over USB; the app reads the
 * epoch parts. Files from before version 5 name no trip, and are trips of one clip.
 */
internal data class ClipName(val startEpochMs: Long, val tripStartEpochMs: Long = startEpochMs) {

    fun toFileName(zone: ZoneId = ZoneId.systemDefault()): String {
        val local = LOCAL_TIME.format(Instant.ofEpochMilli(startEpochMs).atZone(zone))
        return "DashCam_${local}_${startEpochMs}_t$tripStartEpochMs$VIDEO_EXTENSION"
    }

    companion object {
        const val VIDEO_EXTENSION = ".mp4"
        private val NAME = Regex("""DashCam_\d{8}_\d{6}_(\d{1,18})(?:_t(\d{1,18}))?\.mp4""")
        private val LOCAL_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

        /** Null for files this app did not name. */
        fun parse(fileName: String): ClipName? {
            val (start, trip) = NAME.matchEntire(fileName)?.destructured ?: return null
            return ClipName(start.toLong(), if (trip.isEmpty()) start.toLong() else trip.toLong())
        }
    }
}
