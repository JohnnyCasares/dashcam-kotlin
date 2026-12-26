package dev.dashcam.poc.data

import dev.dashcam.poc.domain.LogStore
import dev.dashcam.poc.domain.MomentStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File

/** One file per trip, which only ever grows. The directory must be private and excluded from backups. */
class FileMomentStore private constructor(private val files: LogFiles) : MomentStore, LogStore by files {

    constructor(directory: File, io: CoroutineDispatcher = Dispatchers.IO) : this(LogFiles(directory, "csv", io))

    override suspend fun append(tripId: Long, lines: String) = files.appendLines(tripId, lines, isWrittenThrough = true)

    override suspend fun read(tripId: Long): String? = files.readLines(tripId)
}
