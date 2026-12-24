package dev.dashcam.poc.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TripTrackTest {
    /** One point a second, heading north at [speed] metres per second. */
    private fun drive(seconds: Int, speed: Double, startMs: Long = 0, latitude: Double = 25.0) = (0..seconds).map {
        point(startMs + it * 1_000L, latitude + it * speed / METERS_PER_DEGREE, speed = speed.toFloat())
    }

    private fun summary(vararg segments: List<TrackPoint>) = checkNotNull(TripTrack(segments.toList()).summary())

    @Test
    fun aSteadyDriveHasItsDistanceAndSpeeds() {
        val summary = summary(drive(seconds = 600, speed = 20.0))
        assertEquals(12_000.0, summary.distanceMeters, absoluteTolerance = 30.0)
        assertEquals(20.0, summary.averageSpeed!!, absoluteTolerance = 0.1)
        assertEquals(20f, summary.topSpeed)
        assertEquals(0L to 600_000L, summary.startMs to summary.endMs)
        assertFalse(summary.hasGaps)
    }

    @Test
    fun standingStillAddsNothing() {
        val shaking = (0..600).map {
            val meters = if (it % 2 == 0) 4.0 else -4.0
            point(it * 1_000L, 25.0 + meters / METERS_PER_DEGREE, speed = 0f)
        }
        val track = TripTrack(listOf(shaking))
        assertEquals(0.0, track.summary()!!.distanceMeters)
        assertEquals(0.0, track.summary()!!.averageSpeed)
        assertEquals(0f, track.summary()!!.topSpeed)
        assertTrue(track.route().isEmpty())
    }

    @Test
    fun aStopCountsForTheAverage() {
        val moving = drive(seconds = 100, speed = 20.0)
        val stop = (1..10).map { moving.last().copy(timeMs = 100_000 + it * 10_000L, speed = 0f) }
        val summary = summary(moving + stop)
        assertEquals(10.0, summary.averageSpeed!!, absoluteTolerance = 0.1)
        assertEquals(20f, summary.topSpeed)
    }

    @Test
    fun aSingleJumpIsIgnored() {
        val drive = drive(seconds = 100, speed = 20.0).toMutableList()
        drive[50] = drive[50].copy(latitude = 26.0, speed = 80f)
        val summary = summary(drive)
        assertEquals(2_000.0, summary.distanceMeters, absoluteTolerance = 30.0)
        assertEquals(20f, summary.topSpeed)
    }

    @Test
    fun aConfirmedJumpStartsAnewFromThere() {
        val here = drive(seconds = 100, speed = 20.0)
        val there = drive(seconds = 100, speed = 20.0, startMs = 101_000, latitude = 26.0)
        val track = TripTrack(listOf(here + there))
        assertEquals(4_000.0, track.summary()!!.distanceMeters, absoluteTolerance = 60.0)
        assertEquals(2, track.route().size)
    }

    @Test
    fun aGapIsNotGuessed() {
        val summary = summary(
            drive(seconds = 100, speed = 20.0),
            drive(seconds = 100, speed = 20.0, startMs = 400_000, latitude = 25.1),
        )
        assertEquals(4_000.0, summary.distanceMeters, absoluteTolerance = 60.0)
        assertEquals(20.0, summary.averageSpeed!!, absoluteTolerance = 0.3)
        assertEquals(500_000L, summary.endMs - summary.startMs)
        assertTrue(summary.hasGaps)
    }

    @Test
    fun badPositionsAreNoRoute() {
        val track = TripTrack(listOf(drive(seconds = 600, speed = 20.0).map { it.copy(accuracy = 2_000f) }))
        val summary = track.summary()!!
        assertEquals(0.0, summary.distanceMeters)
        assertNull(summary.averageSpeed)
        assertNull(summary.topSpeed)
        assertTrue(track.route().isEmpty())
    }

    @Test
    fun badPositionsInBetweenChangeNothing() {
        val drive = drive(seconds = 600, speed = 20.0).mapIndexed { i, point ->
            if (i % 3 == 0) point else point.copy(latitude = point.latitude + 0.001, accuracy = 80f)
        }
        assertEquals(12_000.0, summary(drive).distanceMeters, absoluteTolerance = 60.0)
    }

    @Test
    fun midnightChangesNothing() {
        val beforeMidnight = 1_798_070_390_000
        val summary = summary(drive(seconds = 20, speed = 20.0, startMs = beforeMidnight))
        assertEquals(400.0, summary.distanceMeters, absoluteTolerance = 20.0)
        assertEquals(20_000L, summary.endMs - summary.startMs)
    }

    @Test
    fun theDateLineIsOnlyALine() {
        val eastwards = (0..100).map {
            val longitude = 179.99 + it * 20 / METERS_PER_DEGREE
            point(it * 1_000L, 0.0, if (longitude > 180) longitude - 360 else longitude)
        }
        val track = TripTrack(listOf(eastwards))
        assertEquals(2_000.0, track.summary()!!.distanceMeters, absoluteTolerance = 30.0)
        val x = track.route().single().map { it.x }
        assertEquals(x.sorted(), x)
        assertEquals(2_000.0, x.last() - x.first(), absoluteTolerance = 30.0)
    }

    @Test
    fun theRouteKeepsItsShape() {
        val north = drive(seconds = 50, speed = 20.0, latitude = 60.0)
        val corner = north.last()
        // A degree of longitude is half as long up here.
        val east = (1..50).map {
            point(50_000L + it * 1_000, corner.latitude, corner.longitude + it * 20 / METERS_PER_DEGREE * 2)
        }
        val route = TripTrack(listOf(north + east)).route().single()
        assertEquals(1_000.0, route.last().x - route.first().x, absoluteTolerance = 30.0)
        assertEquals(1_000.0, route.last().y - route.first().y, absoluteTolerance = 30.0)
    }

    @Test
    fun nothingLoggedHasNoSummary() = assertNull(TripTrack(emptyList()).summary())
}
