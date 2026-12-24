package dev.dashcam.poc.data

import dev.dashcam.poc.domain.Gpx
import dev.dashcam.poc.domain.LogStore
import dev.dashcam.poc.domain.TripLogStore
import dev.dashcam.poc.domain.TripTrack
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * One GPX file per trip, complete after every write. What a phone that lost its power left broken is
 * cut off with the next one. The directory must be private and excluded from backups.
 */
class FileTripLogStore private constructor(private val files: LogFiles) : TripLogStore, LogStore by files {

    constructor(directory: File, io: CoroutineDispatcher = Dispatchers.IO) : this(LogFiles(directory, "gpx", io))

    override suspend fun append(tripId: Long, track: TripTrack, isContinued: Boolean) =
        files.change(tripId) { append(it, track, isContinued) }

    override suspend fun read(tripId: Long): TripTrack? = files.read(tripId)?.let(Gpx::parse)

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

    /** Where new points belong; 0 if there are none yet. */
    private fun endOfPoints(file: RandomAccessFile): Long {
        val length = file.length()
        val end = ByteArray(minOf(length, Gpx.END.length.toLong()).toInt())
        file.seek(length - end.size)
        file.readFully(end)
        if (end.decodeToString() == Gpx.END) return length - end.size
        val lastPoint = file.readAllAsBytes().lastIndexOf(Gpx.POINT_END)
        return if (lastPoint < 0) 0 else lastPoint.toLong() + Gpx.POINT_END.length
    }
}
