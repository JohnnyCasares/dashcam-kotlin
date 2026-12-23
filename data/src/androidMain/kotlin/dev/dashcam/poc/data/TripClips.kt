package dev.dashcam.poc.data

import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.RecordingDraft
import java.io.File

/** The files of the trip that began with [firstId], and what the session is told about them. */
internal class TripClips(
    firstId: String,
    private val files: RecordingFiles,
    private val emit: (RecorderEvent) -> Unit,
) {
    private val tripStartEpochMs = requireNotNull(ClipName.parse(firstId)).startEpochMs
    val first = RecordingDraft(firstId, tripStartEpochMs)

    /**
     * [open] creates the file. The start in the name is counted from the start of the trip, because
     * the clock can be changed on the way.
     */
    fun <T> start(startUs: Long, open: (RecordingDraft, File) -> T): T {
        val name = ClipName(tripStartEpochMs + startUs / US_PER_MS, tripStartEpochMs)
        val clip = RecordingDraft(name.toFileName(), tripStartEpochMs)
        val file = files.pending(clip.id)
        files.openDrafts += clip.id
        val opened = try {
            open(clip, file)
        } catch (e: Exception) {
            file.delete()
            files.openDrafts -= clip.id
            throw e
        }
        emit(RecorderEvent.ClipStarted(first.id, clip))
        return opened
    }

    fun finished(clip: RecordingDraft) = emit(RecorderEvent.ClipFinished(first.id, clip))

    private companion object {
        const val US_PER_MS = 1_000
    }
}
