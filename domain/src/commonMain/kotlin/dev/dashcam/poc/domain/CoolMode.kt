package dev.dashcam.poc.domain

/** How hot the app takes the phone to be. [number] is what gets stored; it must never change. */
enum class CoolLevel(val number: Int) {
    Normal(0),
    Warm(1),
    Hot(2),
    VeryHot(3),
}

/** What said so. [key] is what gets stored; it must never change. */
enum class CoolReason(val key: String) {
    Status("status"),
    Headroom("headroom"),
    Battery("battery"),
}

data class CoolState(
    val level: CoolLevel = CoolLevel.Normal,
    /** Null for [CoolLevel.Normal]. */
    val reason: CoolReason? = null,
    /** The newest reading says so too. Otherwise the phone is cooler, or nobody knows, and [level] only waits to fall. */
    val isReached: Boolean = true,
)

/** An answer that is only repeated keeps the time it was taken at. */
data class Measurement(val value: Float, val takenAtMs: Long)

/** How hot the phone is at one moment. Null is what it does not tell. */
data class HeatReading(
    /** By a clock that goes on evenly, like every [Measurement.takenAtMs]. */
    val atMs: Long,
    val status: HeatStatus? = null,
    /** 1 is where [HeatStatus.Severe] begins. */
    val headroom: Measurement? = null,
    /** Its temperature in degrees Celsius. */
    val battery: Measurement? = null,
)

/**
 * Turns the readings from one use of the camera into a level: up at once, but down slowly, so that it does not change
 * all the time around a limit. [headroomLimits] are those of the phone itself, if it tells any.
 */
class CoolMode(headroomLimits: Map<HeatStatus, Float> = emptyMap()) {
    /** The [limits] are those of the three levels above [CoolLevel.Normal]. */
    private class Source(
        val reason: CoolReason,
        val limits: List<Float>,
        /** How far below a limit it is really cooler, and not just around the limit. */
        val margin: Float,
        val needsConfirmation: Boolean = true,
    ) {
        private var last: Measurement? = null
        private var beforeLast: Measurement? = null
        val isKnown get() = last != null

        /** False if this is nothing new. */
        fun add(measurement: Measurement?): Boolean {
            if (measurement == null || measurement.takenAtMs == last?.takenAtMs) return false
            beforeLast = last
            last = measurement
            return true
        }

        fun forgetOld(nowMs: Long) {
            if (last?.let { nowMs - it.takenAtMs >= SILENCE_MS } == true) {
                last = null
                beforeLast = null
            }
        }

        fun reached(isFirst: Boolean): CoolLevel {
            val value = last?.value ?: return CoolLevel.Normal
            val confirmed =
                if (needsConfirmation && !isFirst) minOf(value, beforeLast?.value ?: return CoolLevel.Normal) else value
            return CoolLevel.entries[limits.indexOfLast { confirmed >= it } + 1]
        }

        fun reachesNow(level: CoolLevel): Boolean =
            level == CoolLevel.Normal || last?.let { it.value >= limits[level.ordinal - 1] } == true

        /** Whether it is still too warm to leave [level]. */
        fun holds(level: CoolLevel): Boolean = last?.let { it.value > limits[level.ordinal - 1] - margin } == true
    }

    private val status = Source(
        CoolReason.Status,
        STATUS_LIMITS.map { it.ordinal.toFloat() },
        // From one status to the next.
        margin = 1f,
        needsConfirmation = false,
    )
    private val headroom = Source(
        CoolReason.Headroom,
        STATUS_LIMITS.mapIndexed { i, status -> headroomLimits[status] ?: HEADROOM_LIMITS[i] },
        margin = 0.05f,
    )
    private val battery = Source(CoolReason.Battery, BATTERY_LIMITS, margin = 2f)

    private var coolerSinceMs: Long? = null

    /** The first reading has to do without confirmation, because the next recording is to begin by it. */
    private var isFirst = true

    var state = CoolState()
        private set

    /** The new [state]. */
    fun next(reading: HeatReading): CoolState {
        val news = listOf(
            status.add(reading.status?.let { Measurement(it.ordinal.toFloat(), reading.atMs) }),
            // 0 is also what a phone answers that does not know it.
            headroom.add(reading.headroom?.takeIf { it.value > 0 }),
            battery.add(reading.battery),
        )
        val sources = listOf(status, headroom, battery)
        sources.forEach { it.forgetOld(reading.atMs) }
        // The battery gets warm late, so it only counts where nothing better is known.
        val counting = sources.filter { it.isKnown && (it !== battery || !headroom.isKnown) }
        val wasFirst = isFirst
        isFirst = false
        val hottest = counting.maxByOrNull { it.reached(wasFirst) }
        if (hottest == null) {
            state = state.copy(isReached = state.level == CoolLevel.Normal)
            return state
        }
        val reached = hottest.reached(wasFirst)
        val level = state.level
        when {
            reached > level -> {
                state = CoolState(reached, hottest.reason)
                coolerSinceMs = null
            }
            level == CoolLevel.Normal || counting.any { it.holds(level) } -> coolerSinceMs = null
            // Without a new number nothing is known about now.
            true in news -> coolDown(reading.atMs)
        }
        state = state.copy(isReached = counting.any { it.reachesNow(state.level) })
        return state
    }

    private fun coolDown(nowMs: Long) {
        val sinceMs = coolerSinceMs ?: nowMs
        if (nowMs - sinceMs < COOLING_MS) {
            coolerSinceMs = sinceMs
            return
        }
        val lower = CoolLevel.entries[state.level.ordinal - 1]
        state = CoolState(lower, state.reason.takeIf { lower != CoolLevel.Normal })
        // The next level takes as long again.
        coolerSinceMs = nowMs
    }

    private companion object {
        const val SILENCE_MS = 5 * 60_000L
        const val COOLING_MS = 5 * 60_000L
        val STATUS_LIMITS = listOf(HeatStatus.Light, HeatStatus.Moderate, HeatStatus.Severe)
        val HEADROOM_LIMITS = listOf(0.85f, 0.95f, 1f)

        /** Assumed, until logs of real drives say better. */
        val BATTERY_LIMITS = listOf(40f, 43f, 45f)
    }
}
