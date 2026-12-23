package dev.dashcam.poc.data

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Where videos live and how they are named. Unfinished files are kept in a sibling directory so
 * that the gallery can never list them.
 *
 * [root] returns null while the storage is unavailable.
 */
class RecordingFiles(private val root: () -> File?) {

    fun finished(id: String) = File(finishedDirectory(), id)

    fun pending(id: String) = File(pendingDirectory(), id)

    fun listFinished(): List<File> = finishedDirectory().videos()

    fun listPending(): List<File> = pendingDirectory().videos()

    fun freeBytes(): Long = finishedDirectory().usableSpace

    private fun finishedDirectory() = directory("recordings")

    private fun pendingDirectory() = directory("recordings-pending")

    private fun directory(name: String): File {
        val directory = File(root() ?: throw IOException("Storage is unavailable"), name)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create $directory")
        }
        return directory
    }

    private fun File.videos(): List<File> =
        listFiles { file -> file.isFile && file.name.endsWith(EXTENSION) }?.toList()
            ?: throw IOException("Cannot list $this")

    companion object {
        private const val EXTENSION = ".mp4"
        private val NAME = Regex("""DashCam_\d{8}_\d{6}_(\d{1,18})\.mp4""")
        private val LOCAL_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

        /** The local time is for people browsing over USB; the epoch part is what the app reads. */
        fun nameFor(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
            val local = LOCAL_TIME.format(Instant.ofEpochMilli(epochMs).atZone(zone))
            return "DashCam_${local}_$epochMs$EXTENSION"
        }

        fun createdAtEpochMs(file: File): Long =
            NAME.matchEntire(file.name)?.groupValues?.get(1)?.toLong() ?: file.lastModified()
    }
}
