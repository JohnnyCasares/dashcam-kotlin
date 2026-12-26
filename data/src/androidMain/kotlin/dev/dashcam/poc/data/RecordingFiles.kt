package dev.dashcam.poc.data

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Where videos live. Unfinished files are kept in a sibling directory so that the gallery can never
 * list them, and videos to keep in another one, which automatic deletion never opens.
 *
 * [root] returns null while the storage is unavailable.
 */
class RecordingFiles(private val root: () -> File?) {

    /**
     * Names of the drafts this process is still writing, which must not be recovered. Usable from any
     * thread. A name is added before its file is created, so a listed file missing here is abandoned.
     */
    val openDrafts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Wherever the video is now. */
    fun finished(id: String): File {
        val kept = kept(id)
        val unkept = unkept(id)
        // The last look is for a video that was moved between the first two.
        return if (!kept.isFile && (unkept.isFile || !kept.isFile)) unkept else kept
    }

    fun unkept(id: String) = File(directory("recordings"), id)

    fun kept(id: String) = File(directory("recordings-kept"), id)

    fun pending(id: String) = File(pendingDirectory(), id)

    /** A name in both directories is listed once, as kept. */
    fun listFinished(): List<File> {
        val kept = listKept()
        return kept + unkeptBeside(kept)
    }

    fun listUnkept(): List<File> = unkeptBeside(listKept())

    private fun unkeptBeside(kept: List<File>): List<File> {
        val keptNames = kept.mapTo(mutableSetOf()) { it.name }
        return directory("recordings").videos().filter { it.name !in keptNames }
    }

    fun listKept(): List<File> = directory("recordings-kept").videos()

    fun listPending(): List<File> = pendingDirectory().videos()

    fun freeBytes(): Long = directory("recordings").usableSpace

    private fun pendingDirectory() = directory("recordings-pending")

    private fun directory(name: String): File {
        val directory = File(root() ?: throw IOException("Storage is unavailable"), name)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create $directory")
        }
        return directory
    }

    private fun File.videos(): List<File> =
        listFiles { file -> file.isFile && file.name.endsWith(ClipName.VIDEO_EXTENSION) }?.toList()
            ?: throw IOException("Cannot list $this")
}
