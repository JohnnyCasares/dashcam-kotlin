package dev.dashcam.poc.data

import dev.dashcam.poc.domain.Gpx
import dev.dashcam.poc.domain.TripLogStore
import dev.dashcam.poc.domain.TripTrack
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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

/**
 * One GPX file per trip, complete after every write. What a phone that lost its power left broken is
 * cut off with the next one. [directory] must be private and excluded from backups.
 */
class FileTripLogStore(
    private val directory: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : TripLogStore {
    private val mutex = Mutex()

    private val _trips = MutableStateFlow<Set<Long>?>(null)
    override val trips: StateFlow<Set<Long>?> = _trips.asStateFlow()

    override suspend fun load() = locked {
        val files = directory.listFiles() ?: if (directory.exists()) throw IOException("Cannot list the logs") else emptyArray()
        _trips.value = files.mapNotNullTo(mutableSetOf()) { NAME.matchEntire(it.name)?.groupValues?.get(1)?.toLongOrNull() }
    }

    override suspend fun append(tripId: Long, track: TripTrack, isContinued: Boolean) = locked {
        directory.mkdirs()
        val file = file(tripId)
        RandomAccessFile(file, "rw").use { append(it, track, isContinued) }
        _trips.update { it?.plus(tripId) }
    }

    override suspend fun read(tripId: Long): TripTrack? = locked {
        file(tripId).takeIf { it.isFile }?.let { Gpx.parse(it.readText()) }
    }

    override suspend fun delete(tripId: Long): Boolean = locked {
        val file = file(tripId)
        val isGone = file.delete() || !file.exists()
        if (isGone) _trips.update { it?.minus(tripId) }
        isGone
    }

    private fun append(file: RandomAccessFile, track: TripTrack, isContinued: Boolean) {
        val end = endOfPoints(file)
        val before = when {
            end == 0L -> Gpx.START
            isContinued -> ""
            else -> Gpx.NEW_SEGMENT
        }
        try {
            // In one go, so that the file is never without its end.
            file.replaceFrom(end, before + Gpx.points(track) + Gpx.END)
        } catch (e: IOException) {
            try {
                file.replaceFrom(end, if (end == 0L) "" else Gpx.END)
            } catch (_: IOException) {
                // Then the next write cuts off the broken end.
            }
            throw e
        }
    }

    private fun RandomAccessFile.replaceFrom(position: Long, text: String) {
        seek(position)
        write(text.toByteArray())
        setLength(filePointer)
    }

    /** Where new points belong; 0 if there are none yet. */
    private fun endOfPoints(file: RandomAccessFile): Long {
        val length = file.length()
        val end = ByteArray(minOf(length, Gpx.END.length.toLong()).toInt())
        file.seek(length - end.size)
        file.readFully(end)
        if (end.decodeToString() == Gpx.END) return length - end.size
        val all = ByteArray(length.toInt())
        file.seek(0)
        file.readFully(all)
        // One character a byte, whatever the broken part contains.
        val lastPoint = all.toString(Charsets.ISO_8859_1).lastIndexOf(Gpx.POINT_END)
        return if (lastPoint < 0) 0 else lastPoint.toLong() + Gpx.POINT_END.length
    }

    private fun file(tripId: Long) = File(directory, "$tripId.gpx")

    private suspend fun <T> locked(action: () -> T): T = withContext(io) { mutex.withLock { action() } }

    private companion object {
        val NAME = Regex("([0-9]+)\\.gpx")
    }
}
