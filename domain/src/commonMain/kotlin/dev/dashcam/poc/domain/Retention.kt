package dev.dashcam.poc.domain

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** [key] is what gets stored; it must never change. */
enum class RetentionUnit(val key: Char, internal val calendarUnit: DateTimeUnit) {
    Days('d', DateTimeUnit.DAY),
    Weeks('w', DateTimeUnit.WEEK),
    Months('m', DateTimeUnit.MONTH),
    Years('y', DateTimeUnit.YEAR),
}

/** How long videos stay that are not kept. */
data class RetentionPeriod(val count: Int, val unit: RetentionUnit) {
    init {
        require(count in COUNTS)
    }

    companion object {
        val COUNTS = 1..99
    }
}

/** Videos that began before this are old. Counted by calendar: a month before 31 March is 28 February. */
fun RetentionPeriod.cutoff(now: Instant, zone: TimeZone): Instant = now.minus(count, unit.calendarUnit, zone)

/** What may be deleted for its age, oldest first. Anything doubtful is left out. */
fun expiredClips(clips: List<Recording>, cutoff: Instant, now: Instant, inUse: Set<String>): List<Recording> = clips
    .filter { it.isDeletable(now, inUse) && it.createdAt < cutoff }
    // It may be unreadable only for now.
    .filter { it.durationMs != null || it.createdAt < now - DAMAGED_GRACE }
    .sortedBy { it.createdAtEpochMs }

/**
 * What may be deleted to make room, in the order it should go: first older trips, then those of their
 * clips that are still [needed], and the running trip last, because it matters most. Each oldest first.
 * Damaged videos have no grace here, because space is needed now.
 */
fun clipsForSpace(
    clips: List<Recording>,
    runningTripId: Long?,
    now: Instant,
    inUse: Set<String>,
    needed: Set<String> = emptySet(),
): List<Recording> = clips
    .filter { it.isDeletable(now, inUse) && it.sizeBytes > 0 }
    .sortedWith(compareBy({ it.tripId == runningTripId }, { it.id in needed }, { it.createdAtEpochMs }))

/** Whether videos that are never deleted by themselves take half of what is there for videos. */
fun isHalfKept(clips: List<Recording>, freeBytes: Long): Boolean {
    val kept = clips.filter { it.isKept }.sumOf { it.sizeBytes }
    return kept > 0 && kept * 2 >= clips.sumOf { it.sizeBytes } + freeBytes
}

enum class AgeCheck {
    Run,

    /** The clock may be wrong, which would make every video look old. */
    Ask,
    Skip,
}

/** [lastRun] is null when it is not known, although there is one for every period that was ever set. */
fun ageCheck(now: Instant, lastRun: Instant?, hasExpired: Boolean): AgeCheck = when {
    lastRun != null && now < lastRun -> AgeCheck.Skip
    hasExpired && (lastRun == null || now - lastRun > TRUSTED_CLOCK_STEP) -> AgeCheck.Ask
    else -> AgeCheck.Run
}

private val Recording.createdAt get() = Instant.fromEpochMilliseconds(createdAtEpochMs)

private fun Recording.isDeletable(now: Instant, inUse: Set<String>) =
    !isKept && isDateKnown && createdAt <= now && id !in inUse

private val DAMAGED_GRACE = 1.days
private val TRUSTED_CLOCK_STEP = 7.days
