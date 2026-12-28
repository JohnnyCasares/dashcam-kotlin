package dev.dashcam.poc.domain

import kotlin.math.sqrt

/** What [ImpactDetector] goes by: how strong the last 150 ms were. */
data class ImpactFigures(
    /** The highest acceleration in g, with gravity. */
    val highest: Float,
    /** In km/h, over all axes. */
    val changeOfSpeed: Float,
    /** For how long the force was strong. */
    val strongMs: Int,
) {
    fun orHigher(other: ImpactFigures) = ImpactFigures(
        maxOf(highest, other.highest),
        maxOf(changeOfSpeed, other.changeOfSpeed),
        maxOf(strongMs, other.strongMs),
    )
}

/**
 * Tells from the acceleration of the phone whether the car was hit. Why the limits are what they are, and what is
 * missed or taken for an impact by mistake, is in docs/PLAN-V11.md, section 4.
 *
 * All times are in nanoseconds on the clock of the sensor, and say when something was measured, not when it arrived.
 */
class ImpactDetector {
    private val times = LongArray(CAPACITY)
    private val xs = FloatArray(CAPACITY)
    private val ys = FloatArray(CAPACITY)
    private val zs = FloatArray(CAPACITY)
    private var count = 0
    private var newest = -1

    private var lastJoltNs: Long? = null
    private var gravity: FloatArray? = null
    private var gravityNs = 0L

    private var weightlessSinceNs: Long? = null
    private var lastFallNs: Long? = null

    private var standingSinceNs: Long? = null
    private var lastStandingNs = 0L

    private var lastImpactNs: Long? = null

    /** As of the last value. Null if there was no jolt that is worth calculating, or if gravity is not known yet. */
    var figures: ImpactFigures? = null
        private set

    /**
     * Takes the acceleration in g on the three axes of the phone, with gravity. Returns true for the value with which
     * an impact is certain, and then not again for a second.
     */
    fun addAcceleration(timeNs: Long, x: Float, y: Float, z: Float): Boolean {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return false
        if (count > 0 && timeNs <= times[newest]) return false

        val total = length(x, y, z)
        watchForFall(timeNs, total)
        if (total > MIN_TOTAL) {
            if (!isWithin(WINDOW_NS, lastJoltNs, timeNs) || timeNs - gravityNs > GRAVITY_VALID_NS) {
                gravity = gravityBefore(timeNs)
                gravityNs = timeNs
            }
            lastJoltNs = timeNs
        }
        store(timeNs, x, y, z)

        val push = if (isWithin(WINDOW_NS, lastJoltNs, timeNs)) pushBefore(timeNs) else null
        figures = push?.figures
        val isImpact = push != null &&
            push.isImpact &&
            !isWithin(PAUSE_NS, lastImpactNs, timeNs) &&
            !isWithin(FALL_COUNTS_NS, lastFallNs, timeNs) &&
            !hasStood(timeNs)
        if (isImpact) lastImpactNs = timeNs
        return isImpact
    }

    /** Takes that the position is known at this time. An approximate one says nothing about standing: leave it out. */
    fun addPosition(timeNs: Long, isStanding: Boolean) {
        if (!isStanding) {
            standingSinceNs = null
        } else if (standingSinceNs == null || timeNs - lastStandingNs > MAX_POSITION_GAP_NS) {
            standingSinceNs = timeNs
        }
        lastStandingNs = timeNs
    }

    private fun hasStood(nowNs: Long): Boolean {
        val since = standingSinceNs ?: return false
        return nowNs - since >= STOOD_NS && nowNs - lastStandingNs <= MAX_POSITION_GAP_NS
    }

    private fun watchForFall(timeNs: Long, total: Float) {
        if (total >= MAX_WEIGHTLESS) {
            weightlessSinceNs = null
            return
        }
        val since = weightlessSinceNs?.takeIf { timeNs - times[newest] <= MAX_GAP_NS } ?: timeNs
        weightlessSinceNs = since
        if (timeNs - since >= MIN_FALL_NS) lastFallNs = timeNs
    }

    /** [change] is that of the speed, as acceleration in g times nanoseconds. */
    private class Push(private val highest: Float, private val change: Double, private val strongNs: Long) {
        /** Whether the speed has changed enough, and by a force that was strong for long enough. */
        val isImpact get() = strongNs >= MIN_STRONG_NS && change >= MIN_CHANGE_G_NS
        val figures get() = ImpactFigures(highest, (change / G_NS_PER_KMH).toFloat(), (strongNs / MS).toInt())
    }

    /** What happened in the time before [nowNs]. */
    private fun pushBefore(nowNs: Long): Push? {
        val gravity = gravity ?: return null
        var highest = length(xs[newest], ys[newest], zs[newest])
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var strongNs = 0L
        forEachStep(nowNs - WINDOW_NS) { older, newer, stepNs ->
            // Every value stands for half of the time to each of its neighbours.
            val halfNs = stepNs / 2
            highest = maxOf(highest, length(xs[older], ys[older], zs[older]))
            for (i in intArrayOf(older, newer)) {
                val dx = xs[i] - gravity[0]
                val dy = ys[i] - gravity[1]
                val dz = zs[i] - gravity[2]
                x += dx.toDouble() * halfNs
                y += dy.toDouble() * halfNs
                z += dz.toDouble() * halfNs
                val isStrong = length(dx, dy, dz) > MIN_FORCE && length(xs[i], ys[i], zs[i]) > MIN_TOTAL
                if (isStrong) strongNs += halfNs
            }
        }
        return Push(highest, sqrt(x * x + y * y + z * z), strongNs)
    }

    /** The median is not moved by single jolts. Null if there are too few values to tell. */
    private fun gravityBefore(timeNs: Long): FloatArray? {
        val fromNs = timeNs - GRAVITY_NS
        var knownNs = 0L
        forEachStep(fromNs) { _, _, stepNs -> knownNs += stepNs }
        if (knownNs < MIN_KNOWN_NS) return null
        val size = (0 until count).firstOrNull { times[back(it)] < fromNs } ?: count
        return floatArrayOf(median(xs, size), median(ys, size), median(zs, size))
    }

    private fun median(values: FloatArray, size: Int): Float {
        val sorted = FloatArray(size) { values[back(it)] }
        sorted.sort()
        return sorted[size / 2]
    }

    /** Goes from the newest value back to [fromNs]. What happened in a gap is not known, so it is left out. */
    private inline fun forEachStep(fromNs: Long, action: (older: Int, newer: Int, stepNs: Long) -> Unit) {
        for (i in 1 until count) {
            val older = back(i)
            val newer = back(i - 1)
            if (times[older] < fromNs) return
            val stepNs = times[newer] - times[older]
            if (stepNs <= MAX_GAP_NS) action(older, newer, stepNs)
        }
    }

    private fun store(timeNs: Long, x: Float, y: Float, z: Float) {
        newest = (newest + 1) % CAPACITY
        times[newest] = timeNs
        xs[newest] = x
        ys[newest] = y
        zs[newest] = z
        if (count < CAPACITY) count++
    }

    private fun back(steps: Int): Int = (newest - steps + CAPACITY) % CAPACITY

    private fun isWithin(spanNs: Long, eventNs: Long?, nowNs: Long) = eventNs != null && nowNs - eventNs <= spanNs

    private fun length(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)

    companion object {
        private const val MS = 1_000_000L
        private const val SECOND = 1_000 * MS

        /** Values further apart say nothing about the time between them. */
        internal const val MAX_GAP_NS = 50 * MS

        /** Ten seconds at 200 values a second. From a faster sensor it holds less, which is still enough. */
        private const val CAPACITY = 2_000

        private const val WINDOW_NS = 150 * MS

        /** 1 km/h, as acceleration in g times nanoseconds. */
        private const val G_NS_PER_KMH = 1 / 3.6 / 9.80665 * SECOND
        private const val MIN_CHANGE_G_NS = 8 / 3.6 / 9.80665 * SECOND
        private const val MIN_STRONG_NS = 40 * MS

        /** In g, without gravity. */
        private const val MIN_FORCE = 2f

        /** In g, with gravity. Turning the phone changes the force without gravity, but not this. */
        private const val MIN_TOTAL = 2.2f

        private const val GRAVITY_NS = 10 * SECOND
        private const val GRAVITY_VALID_NS = SECOND / 2
        private const val MIN_KNOWN_NS = 2 * SECOND

        private const val MAX_WEIGHTLESS = 0.3f
        private const val MIN_FALL_NS = 150 * MS
        private const val FALL_COUNTS_NS = SECOND

        private const val STOOD_NS = 300 * SECOND
        private const val MAX_POSITION_GAP_NS = 10 * SECOND

        private const val PAUSE_NS = SECOND
    }
}
