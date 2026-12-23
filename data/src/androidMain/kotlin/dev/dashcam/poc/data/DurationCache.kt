package dev.dashcam.poc.data

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers durations across launches, because reading one means opening the video. A lost or damaged
 * [file] only costs the time to read them again.
 */
class DurationCache(private val file: File) {
    private data class Key(val name: String, val sizeBytes: Long)

    private val durations = ConcurrentHashMap<Key, Long>()

    @Volatile
    private var isSaved = true

    /** Reads the video only if this name and size are new. Failures are not remembered: they can be temporary. */
    fun durationMs(video: File, read: (File) -> Long?): Long? {
        val key = Key(video.name, video.length())
        return durations[key] ?: read(video)?.also {
            durations[key] = it
            isSaved = false
        }
    }

    fun load() {
        val lines = try {
            file.readLines()
        } catch (_: IOException) {
            return
        }
        for (line in lines) {
            val parts = line.split('\t', limit = 3)
            val durationMs = parts[0].toLongOrNull() ?: continue
            val sizeBytes = parts.getOrNull(1)?.toLongOrNull() ?: continue
            if (parts.size == 3 && durationMs > 0) durations.putIfAbsent(Key(parts[2], sizeBytes), durationMs)
        }
    }

    /** Forgets everything except [names]. */
    fun save(names: Set<String>) {
        if (durations.keys.removeAll { it.name !in names }) isSaved = false
        if (isSaved) return
        isSaved = true
        try {
            val unfinished = File("${file.path}.new")
            unfinished.writeText(
                durations.entries.joinToString("") { (key, durationMs) -> "$durationMs\t${key.sizeBytes}\t${key.name}\n" },
            )
            if (!unfinished.renameTo(file)) isSaved = false
        } catch (_: IOException) {
            isSaved = false
        }
    }
}
