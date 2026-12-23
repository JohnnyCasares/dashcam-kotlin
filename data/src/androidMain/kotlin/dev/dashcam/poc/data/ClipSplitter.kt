package dev.dashcam.poc.data

import java.nio.ByteBuffer

/** One encoded picture or piece of sound. Times count from the first picture of the trip. */
internal class ClipSample(
    val track: Int,
    val timeUs: Long,
    val isKeyFrame: Boolean,
    val flags: Int,
    val data: ByteBuffer,
    val offset: Int,
    val size: Int,
) {
    /** The encoder reuses [data] as soon as a sample has been handed over. */
    fun copy(): ClipSample {
        val source = data.duplicate()
        source.limit(offset + size).position(offset)
        val copied = ByteBuffer.allocateDirect(size).put(source)
        copied.flip()
        return ClipSample(track, timeUs, isKeyFrame, flags, copied, offset = 0, size)
    }
}

/** One file being written. */
internal interface ClipWriter {
    /** [timeUs] counts from the start of this file. */
    fun write(sample: ClipSample, timeUs: Long)

    /** Lets go of the file even when it throws. */
    fun close()
}

/**
 * Spreads one recording over several files, without losing anything in between. A file can only begin
 * with a keyframe, and sound arrives both earlier and later than the picture it belongs to.
 *
 * Not thread-safe.
 */
internal class ClipSplitter(
    first: ClipWriter,
    private val clipLengthUs: Long,
    private val videoTrack: Int,
    private val hasSound: Boolean,
    /** Starts the file for the clip that begins at the given time. After a failure nothing of it is left. */
    private val openClip: (startUs: Long) -> ClipWriter,
    /** The writer has let go of its file, although perhaps not successfully. */
    private val onClosed: (ClipWriter) -> Unit,
    private val log: (message: String, cause: Exception?) -> Unit,
) {
    private var current = first
    private var currentStartUs = 0L

    /** Still open for late sound. */
    private var previous: ClipWriter? = null
    private var previousStartUs = 0L

    /** Sound from after [dueUs], until it is known where the next clip begins. */
    private val heldSound = ArrayDeque<ClipSample>()
    private var dueUs = clipLengthUs
    private var isKeyFrameOverdue = false

    /** Throws when the current file cannot be written; the recording then has to end. */
    fun write(sample: ClipSample) {
        if (sample.track == videoTrack) writeVideo(sample) else writeSound(sample)
    }

    fun close() {
        closePrevious()
        try {
            writeHeldSound()
        } finally {
            current.close()
        }
    }

    private fun writeVideo(sample: ClipSample) {
        if (sample.isKeyFrame && sample.timeUs >= dueUs && switchAt(sample)) return
        stopWaitingIfOverdue(sample.timeUs)
        if (sample.timeUs >= currentStartUs + LATE_SOUND_LIMIT_US) closePrevious()
        writeToCurrent(sample)
    }

    private fun writeSound(sample: ClipSample) {
        val isLate = sample.timeUs < currentStartUs
        val late = previous.takeIf { isLate }
        if (!isLate) closePrevious()
        stopWaitingIfOverdue(sample.timeUs)
        when {
            late != null -> writeLate(late, sample)
            isLate -> log("Dropped sound that came too late", null)
            sample.timeUs >= dueUs && !isKeyFrameOverdue -> heldSound += sample.copy()
            else -> writeToCurrent(sample)
        }
    }

    /** False if the next file cannot be started, in which case the current one simply goes on. */
    private fun switchAt(keyFrame: ClipSample): Boolean {
        val startUs = keyFrame.timeUs
        val next = try {
            openClip(startUs)
        } catch (e: Exception) {
            log("Cannot start the next clip, continuing in the current one", e)
            setDue(startUs + RETRY_AFTER_US)
            writeHeldSound()
            return false
        }
        closePrevious()
        val finished = current
        previous = finished
        previousStartUs = currentStartUs
        current = next
        currentStartUs = startUs
        setDue(startUs + clipLengthUs)

        val (before, after) = heldSound.partition { it.timeUs < startUs }
        heldSound.clear()
        before.forEach { writeLate(finished, it) }
        writeToCurrent(keyFrame)
        after.forEach(::writeToCurrent)
        if (after.isNotEmpty() || !hasSound) closePrevious()
        return true
    }

    private fun setDue(timeUs: Long) {
        dueUs = timeUs
        isKeyFrameOverdue = false
    }

    private fun stopWaitingIfOverdue(timeUs: Long) {
        if (isKeyFrameOverdue || timeUs < dueUs + KEY_FRAME_LIMIT_US) return
        isKeyFrameOverdue = true
        writeHeldSound()
    }

    private fun writeHeldSound() {
        while (heldSound.isNotEmpty()) writeToCurrent(heldSound.removeFirst())
    }

    private fun writeToCurrent(sample: ClipSample) = current.write(sample, sample.timeUs - currentStartUs)

    /** The clip is complete except for this, so a failure is no reason to end the recording. */
    private fun writeLate(writer: ClipWriter, sample: ClipSample) {
        try {
            writer.write(sample, sample.timeUs - previousStartUs)
        } catch (e: Exception) {
            log("Cannot add late sound", e)
        }
    }

    private fun closePrevious() {
        val writer = previous ?: return
        previous = null
        try {
            writer.close()
        } catch (e: Exception) {
            log("Cannot finish a clip", e)
        }
        onClosed(writer)
    }

    private companion object {
        const val KEY_FRAME_LIMIT_US = 5_000_000L
        const val LATE_SOUND_LIMIT_US = 2_000_000L
        const val RETRY_AFTER_US = 10_000_000L
    }
}
