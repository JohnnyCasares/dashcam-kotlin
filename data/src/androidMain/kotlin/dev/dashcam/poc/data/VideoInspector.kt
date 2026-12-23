package dev.dashcam.poc.data

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import java.io.ByteArrayOutputStream
import java.io.File

interface VideoInspector {
    /** Null if the file cannot be read as a video. */
    fun durationMs(file: File): Long?

    /** The first frame as JPEG, or null if it cannot be decoded. */
    fun thumbnail(file: File): ByteArray?
}

class AndroidVideoInspector : VideoInspector {

    override fun durationMs(file: File): Long? = read(file) { retriever ->
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        // A clip that ended right after it began holds a single frame, which has no length of its own.
        if (durationMs == 0L && firstFrame(retriever) != null) SINGLE_FRAME_MS else durationMs
    }

    override fun thumbnail(file: File): ByteArray? = read(file) { retriever ->
        firstFrame(retriever)?.let { frame ->
            val jpeg = ByteArrayOutputStream()
            frame.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, jpeg)
            frame.recycle()
            jpeg.toByteArray()
        }
    }

    private fun firstFrame(retriever: MediaMetadataRetriever): Bitmap? =
        retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMBNAIL_SIZE, THUMBNAIL_SIZE)

    /** The retriever reports damaged files with various RuntimeExceptions. */
    private fun <T> read(file: File, block: (MediaMetadataRetriever) -> T?): T? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            block(retriever)
        } catch (_: RuntimeException) {
            null
        } finally {
            retriever.release()
        }
    }

    private companion object {
        const val SINGLE_FRAME_MS = 1L
        const val THUMBNAIL_SIZE = 480
        const val THUMBNAIL_QUALITY = 80
    }
}
