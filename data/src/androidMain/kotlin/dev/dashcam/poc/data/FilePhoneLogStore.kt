package dev.dashcam.poc.data

import dev.dashcam.poc.domain.LogStore
import dev.dashcam.poc.domain.PhoneLogStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File

/** One CSV file per trip, which only ever grows. The directory must be private and excluded from backups. */
class FilePhoneLogStore private constructor(private val files: LogFiles) : PhoneLogStore, LogStore by files {

    constructor(directory: File, io: CoroutineDispatcher = Dispatchers.IO) : this(LogFiles(directory, "csv", io))

    override suspend fun append(tripId: Long, head: String, rows: String) = files.appendLines(tripId, rows, head)

    override suspend fun read(tripId: Long): String? = files.readLines(tripId)
}
