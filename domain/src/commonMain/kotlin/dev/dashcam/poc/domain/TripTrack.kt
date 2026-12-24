package dev.dashcam.poc.domain

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class TrackPoint(
    val timeMs: Long,
    val latitude: Double,
    val longitude: Double,
    /** Metres per second, as measured by the phone; null if it did not say. */
    val speed: Float?,
    /** Metres; the position is probably no farther off than this. Null if the phone did not say. */
    val accuracy: Float?,
    /** The true time, which [timeMs] is not if the phone's clock was wrong. Null if no satellite told it. */
    val satelliteTimeMs: Long? = null,
) {
    /** Good enough to say where on the road the phone was. */
    val isUsable: Boolean get() = accuracy != null && accuracy <= MAX_USABLE_ACCURACY

    private companion object {
        const val MAX_USABLE_ACCURACY = 50f
    }
}

/** Where a trip went. Between two segments the phone did not know where it was. */
data class TripTrack(val segments: List<List<TrackPoint>>)

data class TripSummary(
    val startMs: Long,
    val endMs: Long,
    val distanceMeters: Double,
    /** Metres per second, with stops but without gaps; null without good positions. */
    val averageSpeed: Double?,
    /** Metres per second; null if none was measured. */
    val topSpeed: Float?,
    val hasGaps: Boolean,
)

/** Metres east and north of the first point. */
data class RoutePoint(val x: Double, val y: Double)

/** Null if nothing was logged. */
fun TripTrack.summary(): TripSummary? {
    val points = segments.flatten()
    if (points.isEmpty()) return null
    val distance = legs().sumOf { leg -> leg.zipWithNext(::metersBetween).sum() }
    val loggedMs = segments.filter { it.isNotEmpty() }.sumOf { it.last().timeMs - it.first().timeMs }
    return TripSummary(
        startMs = points.first().timeMs,
        endMs = points.last().timeMs,
        distanceMeters = distance,
        averageSpeed = if (loggedMs > 0 && points.any { it.isUsable }) distance / (loggedMs / 1_000.0) else null,
        topSpeed = segments.mapNotNull(::topSpeed).maxOrNull(),
        hasGaps = segments.size > 1,
    )
}

/** Lines to draw; empty if the phone went nowhere, or did not know where. */
fun TripTrack.route(): List<List<RoutePoint>> {
    val legs = legs()
    val origin = legs.firstOrNull()?.first() ?: return emptyList()
    val metersPerLongitude = METERS_PER_DEGREE * cos(radians(origin.latitude))
    return legs.map { leg ->
        leg.map {
            RoutePoint(
                x = shortWay(it.longitude - origin.longitude) * metersPerLongitude,
                y = (it.latitude - origin.latitude) * METERS_PER_DEGREE,
            )
        }
    }
}

/** Two neighbours must have it, so that one wrong value does not count. */
private fun topSpeed(segment: List<TrackPoint>): Float? =
    segment.filter { it.isUsable }.mapNotNull { it.speed }.zipWithNext(::minOf).maxOrNull()

/** The points that the route really passed, in lines without jumps. */
private fun TripTrack.legs(): List<List<TrackPoint>> = segments.flatMap(::legsOf).filter { it.size > 1 }

private fun legsOf(segment: List<TrackPoint>): List<List<TrackPoint>> {
    val legs = mutableListOf<MutableList<TrackPoint>>()
    var outlier: TrackPoint? = null
    for (point in segment.filter { it.isUsable }) {
        val last = legs.lastOrNull()?.last()
        if (last == null) {
            legs += mutableListOf(point)
        } else if (canReach(last, point)) {
            outlier = null
            // Farther than both can be wrong, so a phone that stands still goes nowhere.
            if (metersBetween(last, point) > maxOf(uncertainty(last, point), MIN_STEP_METERS)) legs.last() += point
        } else if (outlier != null && canReach(outlier, point)) {
            // Two in a row say the same, so it was no single mistake.
            legs += mutableListOf(point)
            outlier = null
        } else {
            outlier = point
        }
    }
    return legs
}

private fun canReach(from: TrackPoint, to: TrackPoint): Boolean {
    val seconds = (to.timeMs - from.timeMs) / 1_000.0
    return metersBetween(from, to) - uncertainty(from, to) <= MAX_SPEED * seconds
}

private fun uncertainty(a: TrackPoint, b: TrackPoint): Double = (a.accuracy ?: 0f).toDouble() + (b.accuracy ?: 0f)

/** Along the surface of the earth. */
private fun metersBetween(a: TrackPoint, b: TrackPoint): Double {
    val h = sin(radians(b.latitude - a.latitude) / 2).pow(2) +
        cos(radians(a.latitude)) * cos(radians(b.latitude)) * sin(radians(b.longitude - a.longitude) / 2).pow(2)
    return 2 * EARTH_RADIUS_METERS * asin(minOf(1.0, sqrt(h)))
}

/** Across the date line, not around the earth. */
private fun shortWay(degrees: Double): Double = when {
    degrees > 180 -> degrees - 360
    degrees < -180 -> degrees + 360
    else -> degrees
}

private fun radians(degrees: Double) = degrees * PI / 180

private const val EARTH_RADIUS_METERS = 6_371_000.0
internal const val METERS_PER_DEGREE = EARTH_RADIUS_METERS * PI / 180
private const val MIN_STEP_METERS = 10.0

/** Metres per second; no car needs more. */
private const val MAX_SPEED = 90.0
