package dev.dashcam.poc.domain

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Instant

/**
 * GPX 1.1, with one point a line. A file is [START], points, and [END]; new points replace the end and
 * bring it along again. The standard has no speed, so that is in the widely read extension by Garmin,
 * and the accuracy in metres is in one of our own, like the time that the satellites told.
 */
object Gpx {
    const val START = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
        "<gpx version=\"1.1\" creator=\"Colmena\" xmlns=\"http://www.topografix.com/GPX/1/1\"" +
        " xmlns:tpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v2\"" +
        " xmlns:log=\"urn:com.kasahiro.colmena:trip-log:1\">\n<trk><trkseg>\n"
    const val NEW_SEGMENT = "</trkseg><trkseg>\n"
    const val POINT_END = "</trkpt>\n"
    const val END = "</trkseg></trk></gpx>\n"

    fun write(track: TripTrack): String = START + points(track) + END

    /** Without a beginning or an end, so that they can be added to a file. */
    fun points(track: TripTrack): String =
        track.segments.joinToString(NEW_SEGMENT) { it.joinToString("", transform = ::point) }

    private fun point(point: TrackPoint) = buildString {
        append("<trkpt lat=\"${decimal(point.latitude, 7)}\" lon=\"${decimal(point.longitude, 7)}\">")
        append("<time>${Instant.fromEpochMilliseconds(point.timeMs)}</time>")
        if (point.speed != null || point.accuracy != null || point.satelliteTimeMs != null) {
            append("<extensions>")
            point.speed?.let {
                append("<tpx:TrackPointExtension><tpx:speed>${decimal(it.toDouble(), 1)}</tpx:speed>")
                append("</tpx:TrackPointExtension>")
            }
            point.accuracy?.let { append("<log:accuracy>${decimal(it.toDouble(), 1)}</log:accuracy>") }
            point.satelliteTimeMs?.let {
                append("<log:satellite-time>${Instant.fromEpochMilliseconds(it)}</log:satellite-time>")
            }
            append("</extensions>")
        }
        append(POINT_END)
    }

    /** Reads what [write] and [points] produce, and skips whatever is broken. */
    fun parse(text: String): TripTrack = TripTrack(
        text.split(NEW_SEGMENT.trimEnd())
            .map { segment -> POINT.findAll(segment).mapNotNull(::parsePoint).toList() }
            .filter { it.isNotEmpty() },
    )

    private fun parsePoint(match: MatchResult): TrackPoint? {
        val (latitude, longitude, time, rest) = match.destructured
        return TrackPoint(
            timeMs = Instant.parseOrNull(time)?.toEpochMilliseconds() ?: return null,
            latitude = latitude.toDoubleOrNull() ?: return null,
            longitude = longitude.toDoubleOrNull() ?: return null,
            speed = SPEED.find(rest)?.groupValues?.get(1)?.toFloatOrNull(),
            accuracy = ACCURACY.find(rest)?.groupValues?.get(1)?.toFloatOrNull(),
            satelliteTimeMs = SATELLITE_TIME.find(rest)?.groupValues?.get(1)?.let(Instant::parseOrNull)?.toEpochMilliseconds(),
        )
    }

    private val POINT = Regex("""<trkpt lat="([-0-9.]+)" lon="([-0-9.]+)"><time>([^<]+)</time>(.*)</trkpt>""")
    private val SPEED = Regex("<tpx:speed>([0-9.]+)</tpx:speed>")
    private val ACCURACY = Regex("<log:accuracy>([0-9.]+)</log:accuracy>")
    private val SATELLITE_TIME = Regex("<log:satellite-time>([^<]+)</log:satellite-time>")

    /** Never with an exponent, which the format does not allow. */
    private fun decimal(value: Double, digits: Int): String {
        var factor = 1L
        repeat(digits) { factor *= 10 }
        val scaled = (value * factor).roundToLong()
        val sign = if (scaled < 0) "-" else ""
        return "$sign${abs(scaled) / factor}.${(abs(scaled) % factor).toString().padStart(digits, '0')}"
    }
}
