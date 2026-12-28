package dev.dashcam.poc.domain

/** What is worth a line in the log of the impact test. */
internal sealed interface ImpactNote {
    val timeNs: Long
    val figures: ImpactFigures

    /** The rule reacted. [values] are those around it, as far as there are any. */
    class Reaction(
        override val timeNs: Long,
        override val figures: ImpactFigures,
        val values: List<Acceleration>,
    ) : ImpactNote

    /** At least half of the change of speed, but no reaction. */
    class Nearly(override val timeNs: Long, override val figures: ImpactFigures) : ImpactNote
}

/** Watches one uninterrupted row of values and says what to note. A note comes when its last values are there. */
internal class ImpactNotes {
    private class Open(val timeNs: Long, var figures: ImpactFigures)

    private val detector = ImpactDetector()
    private val recent = arrayOfNulls<Acceleration>(CAPACITY)

    /** How many values there were. */
    var count = 0L
        private set
    private var newestNs = 0L
    private var listenedNs = 0L
    private var longestGapNs = 0L
    private val reactions = mutableListOf<Open>()
    private var nearly: Open? = null

    /** How long the values were close enough to each other for the rule to work. */
    val listenedMs: Long get() = listenedNs / NS_PER_MS

    /** Between two values. */
    val longestGapMs: Long get() = longestGapNs / NS_PER_MS

    fun add(value: Acceleration): List<ImpactNote> {
        if (!value.isValid || count > 0 && value.timeNs <= newestNs) return emptyList()
        if (count > 0) {
            val stepNs = value.timeNs - newestNs
            if (stepNs <= ImpactDetector.MAX_GAP_NS) listenedNs += stepNs
            longestGapNs = maxOf(longestGapNs, stepNs)
        }
        newestNs = value.timeNs
        recent[(count % CAPACITY).toInt()] = value
        count++
        watch(value.timeNs, detector.addAcceleration(value.timeNs, value.x, value.y, value.z))
        return finished { newestNs - it.timeNs >= AFTER_NS || it === nearly && newestNs - it.timeNs > BELONGS_NS }
    }

    /** No more values come. */
    fun finish(): List<ImpactNote> = finished { true }

    private val Acceleration.isValid get() = x.isFinite() && y.isFinite() && z.isFinite()

    private fun watch(timeNs: Long, isImpact: Boolean) {
        val figures = detector.figures ?: return
        if (isImpact) {
            reactions += Open(timeNs, figures)
            // It was the beginning of this one.
            nearly = null
            return
        }
        val last = reactions.lastOrNull()?.takeIf { timeNs - it.timeNs <= BELONGS_NS } ?: nearly
        if (last != null) {
            last.figures = last.figures.orHigher(figures)
        } else if (figures.changeOfSpeed >= NEARLY_KMH) {
            nearly = Open(timeNs, figures)
        }
    }

    private fun finished(isOver: (Open) -> Boolean): List<ImpactNote> {
        // Almost always.
        if (reactions.isEmpty() && nearly == null) return emptyList()
        val notes = reactions.filter(isOver).map { ImpactNote.Reaction(it.timeNs, it.figures, valuesAround(it.timeNs)) }
        reactions.removeAll(isOver)
        val near = nearly?.takeIf(isOver) ?: return notes
        nearly = null
        return notes + ImpactNote.Nearly(near.timeNs, near.figures)
    }

    private fun valuesAround(timeNs: Long): List<Acceleration> =
        (maxOf(0, count - CAPACITY) until count)
            .mapNotNull { recent[(it % CAPACITY).toInt()] }
            .filter { it.timeNs - timeNs in -BEFORE_NS..AFTER_NS }

    private companion object {
        const val NS_PER_MS = 1_000_000L
        const val BEFORE_NS = 5_000 * NS_PER_MS
        const val AFTER_NS = 3_000 * NS_PER_MS

        /** What follows within this time is taken for a part of the same. */
        const val BELONGS_NS = 1_000 * NS_PER_MS

        /** Half of what the rule asks for. */
        const val NEARLY_KMH = 4f

        /** Eight seconds from a sensor that is twice as fast as asked. From a faster one, less is kept. */
        const val CAPACITY = 8 * 2 * ACCELERATIONS_PER_SECOND + 100
    }
}
