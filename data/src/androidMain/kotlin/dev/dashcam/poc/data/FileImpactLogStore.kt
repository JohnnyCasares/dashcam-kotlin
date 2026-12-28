package dev.dashcam.poc.data

import dev.dashcam.poc.domain.ImpactLogStore
import dev.dashcam.poc.domain.LogStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File

/** One file per trip, which only ever grows. The directory must be private and excluded from backups. */
class FileImpactLogStore private constructor(private val files: LogFiles) : ImpactLogStore, LogStore by files {

    constructor(directory: File, io: CoroutineDispatcher = Dispatchers.IO) : this(LogFiles(directory, "csv", io))

    override suspend fun append(tripId: Long, head: String, lines: String) =
        files.appendLines(tripId, lines, head, isWrittenThrough = true)

    override suspend fun read(tripId: Long): String? = files.readLines(tripId)

    override suspend fun sizeBytes(): Long = files.sizeBytes()
}
