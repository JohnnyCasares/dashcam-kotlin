package dev.dashcam.poc.data

import dev.dashcam.poc.domain.LogStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** One file per trip. [directory] must be private and excluded from backups. */
internal class LogFiles(
    private val directory: File,
    private val extension: String,
    private val io: CoroutineDispatcher,
) : LogStore {
    private val mutex = Mutex()
    private val name = Regex("([0-9]+)\\.$extension")

    private val _trips = MutableStateFlow<Set<Long>?>(null)
    override val trips: StateFlow<Set<Long>?> = _trips.asStateFlow()

    override suspend fun load() = locked {
        val files = directory.listFiles() ?: if (directory.exists()) throw IOException("Cannot list the logs") else emptyArray()
        _trips.value = files.mapNotNullTo(mutableSetOf()) { name.matchEntire(it.name)?.groupValues?.get(1)?.toLongOrNull() }
    }

    override suspend fun delete(tripId: Long): Boolean = locked {
        val file = file(tripId)
        val isGone = file.delete() || !file.exists()
        if (isGone) _trips.update { it?.minus(tripId) }
        isGone
    }

    suspend fun change(tripId: Long, action: (RandomAccessFile) -> Unit) = locked {
        directory.mkdirs()
        RandomAccessFile(file(tripId), "rw").use(action)
        _trips.update { it?.plus(tripId) }
    }

    /**
     * Adds whole [lines] to the end, or after [head] if there is nothing yet. [isWrittenThrough]: they are safe then
     * even if the phone loses its power next.
     */
    suspend fun appendLines(tripId: Long, lines: String, head: String = "", isWrittenThrough: Boolean = false) =
        change(tripId) { file ->
            val end = endOfLines(file)
            try {
                file.replaceFrom(end, if (end == 0L) head + lines else lines)
                if (isWrittenThrough) file.fd.sync()
            } catch (e: IOException) {
                try {
                    file.setLength(end)
                } catch (_: IOException) {
                    // Then the next write cuts off the broken end.
                }
                throw e
            }
        }

    /** A line that was cut off is left out. Null if there is none. */
    suspend fun readLines(tripId: Long): String? = read(tripId)?.let { it.take(it.lastIndexOf('\n') + 1) }

    /** Where new lines belong; losing power can leave a broken one behind. */
    private fun endOfLines(file: RandomAccessFile): Long {
        val length = file.length()
        if (length == 0L) return 0
        file.seek(length - 1)
        return if (file.read() == '\n'.code) length else file.readAllAsBytes().lastIndexOf('\n') + 1L
    }

    /** Null if there is none. */
    suspend fun read(tripId: Long): String? = locked { file(tripId).takeIf { it.isFile }?.readText() }

    suspend fun sizeBytes(): Long = locked { directory.listFiles().orEmpty().sumOf { it.length() } }

    private fun file(tripId: Long) = File(directory, "$tripId.$extension")

    private suspend fun <T> locked(action: () -> T): T = withContext(io) { mutex.withLock { action() } }
}

/** Puts [text] there, and nothing after it. */
internal fun RandomAccessFile.replaceFrom(position: Long, text: String) {
    seek(position)
    write(text.toByteArray())
    setLength(filePointer)
}

/** One character a byte, whatever a broken part contains. */
internal fun RandomAccessFile.readAllAsBytes(): String {
    val all = ByteArray(length().toInt())
    seek(0)
    readFully(all)
    return all.toString(Charsets.ISO_8859_1)
}
