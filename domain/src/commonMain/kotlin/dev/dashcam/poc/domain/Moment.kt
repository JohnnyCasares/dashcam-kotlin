package dev.dashcam.poc.domain

import kotlin.time.Duration.Companion.seconds

/** Why a moment was saved. [key] is what gets stored; it must never change. */
enum class MomentCause(val key: String) {
    Button("button"),
}

/**
 * A point in time that must not be lost, so the clips around it are kept. Every time here is that of the video, as in
 * the names of the clips.
 */
data class Moment(
    val tripId: Long,
    /** When it was saved first. No other moment of the trip has the same. */
    val timeMs: Long,
    val cause: MomentCause,
    val fromMs: Long = timeMs - BEFORE_MS,
    val untilMs: Long = timeMs + AFTER_MS,
    /** Clips that are kept only because of this moment, and not because the user had kept them before. */
    val lockedClips: Set<String> = emptySet(),
    /** Clips that the user has stopped keeping since. */
    val freedClips: Set<String> = emptySet(),
) {
    /** Without an end that is known, a clip could contain everything after its beginning. */
    fun touches(clip: Recording): Boolean {
        if (clip.tripId != tripId || !clip.isDateKnown) return false
        val endMs = clip.durationMs?.let { clip.createdAtEpochMs + it }
        return clip.createdAtEpochMs < untilMs && (endMs == null || endMs > fromMs)
    }

    fun needs(clip: Recording): Boolean = clip.id !in freedClips && touches(clip)

    /** Where to begin watching: at [fromMs], or at the first thing after it that is left. Null if nothing can be played. */
    fun startIn(clips: List<Recording>): PlaybackStart? = clips
        .filter { it.durationMs != null && touches(it) }
        .minByOrNull { it.createdAtEpochMs }
        ?.let { PlaybackStart(it.id, (fromMs - it.createdAtEpochMs).coerceAtLeast(0)) }

    /** Saved again before it was over: still one moment, which needs all of its clips again. */
    fun extendedAt(timeMs: Long): Moment = copy(untilMs = maxOf(untilMs, timeMs + AFTER_MS), freedClips = emptySet())

    companion object {
        val BEFORE_MS = 30.seconds.inWholeMilliseconds
        val AFTER_MS = 30.seconds.inWholeMilliseconds
    }
}

data class PlaybackStart(val clipId: String, val startMs: Long)

/** Whether the user knows that a moment keeps all of a recording that is not split. */
enum class OneFileNews {
    /** There was no such moment yet, or it was taken back. */
    NotNeeded,

    /** All of a recording was kept, and nobody has said why yet. */
    Due,
    Known,
}

interface MomentNewsStore {
    suspend fun oneFileNews(): OneFileNews

    suspend fun setOneFileNews(news: OneFileNews)
}

/** Keeps the marks of each trip as lines of text. */
interface MomentStore : LogStore {
    /** Adds whole lines, which are safe even if the phone loses its power next. Throws if that is impossible. */
    suspend fun append(tripId: Long, lines: String)

    /** The whole lines. Null if there are none. Throws if they cannot be read. */
    suspend fun read(tripId: Long): String?
}

/** The file format: a line for everything that happened to a moment, so that nothing is ever rewritten. */
internal object MomentCsv {
    private const val SAVED = "saved"
    private const val LOCKED = "locked"
    private const val FREED = "freed"
    private const val TAKEN_BACK = "taken back"

    fun saved(moment: Moment) =
        "$SAVED,${moment.timeMs},${moment.cause.key},${moment.fromMs},${moment.untilMs}\n"

    fun locked(moment: Moment, clipId: String) = "$LOCKED,${moment.timeMs},$clipId\n"

    fun freed(moment: Moment, clipId: String) = "$FREED,${moment.timeMs},$clipId\n"

    fun takenBack(moment: Moment) = "$TAKEN_BACK,${moment.timeMs}\n"

    /** Oldest first. A line that says nothing, such as a damaged one, is skipped. */
    fun parse(tripId: Long, text: String): List<Moment> {
        val moments = mutableMapOf<Long, Moment>()
        for (line in text.lineSequence()) {
            val fields = line.split(',')
            val timeMs = fields.getOrNull(1)?.toLongOrNull() ?: continue
            val known = moments[timeMs]
            if (fields[0] == TAKEN_BACK) moments -= timeMs
            moments[timeMs] = when (fields[0]) {
                SAVED -> parseSaved(tripId, timeMs, fields)?.copy(lockedClips = known?.lockedClips.orEmpty())
                LOCKED -> known?.copy(lockedClips = known.lockedClips + fields.drop(2))
                FREED -> known?.copy(freedClips = known.freedClips + fields.drop(2))
                TAKEN_BACK -> null
                else -> known
            } ?: continue
        }
        return moments.values.sortedBy { it.timeMs }
    }

    private fun parseSaved(tripId: Long, timeMs: Long, fields: List<String>): Moment? {
        val cause = MomentCause.entries.find { it.key == fields.getOrNull(2) } ?: return null
        val fromMs = fields.getOrNull(3)?.toLongOrNull() ?: return null
        val untilMs = fields.getOrNull(4)?.toLongOrNull() ?: return null
        return Moment(tripId, timeMs, cause, fromMs, untilMs)
    }
}
