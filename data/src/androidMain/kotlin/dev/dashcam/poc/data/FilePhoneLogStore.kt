package dev.dashcam.poc.data

import dev.dashcam.poc.domain.LogStore
import dev.dashcam.poc.domain.PhoneLogStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** One CSV file per trip, which only ever grows. The directory must be private and excluded from backups. */
class FilePhoneLogStore private constructor(private val files: LogFiles) : PhoneLogStore, LogStore by files {

    constructor(directory: File, io: CoroutineDispatcher = Dispatchers.IO) : this(LogFiles(directory, "csv", io))

    override suspend fun append(tripId: Long, head: String, rows: String) = files.change(tripId) { file ->
        val end = endOfLines(file)
        try {
            file.replaceFrom(end, if (end == 0L) head + rows else rows)
        } catch (e: IOException) {
            try {
                file.setLength(end)
            } catch (_: IOException) {
                // Then the next write cuts off the broken end.
            }
            throw e
        }
    }

    /** A line that was cut off is left out. */
    override suspend fun read(tripId: Long): String? = files.read(tripId)?.let { it.take(it.lastIndexOf('\n') + 1) }

    /** Where new lines belong; losing power can leave a broken one behind. */
    private fun endOfLines(file: RandomAccessFile): Long {
        val length = file.length()
        if (length == 0L) return 0
        file.seek(length - 1)
        return if (file.read() == '\n'.code) length else file.readAllAsBytes().lastIndexOf('\n') + 1L
    }
}
