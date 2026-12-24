package dev.dashcam.poc.domain

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class GpxTest {
    private val track = TripTrack(
        listOf(
            listOf(
                point(1_798_070_399_500, 25.7616798, -80.1917902, speed = 13.42f),
                point(1_798_070_400_500, 25.7617, -80.1918, speed = null),
            ),
            listOf(point(1_798_070_500_000, -0.0000012, 0.0000001, speed = 0f, accuracy = null)),
        ),
    )

    @Test
    fun whatIsWrittenCanBeRead() {
        val rounded = track.segments[0][0].copy(speed = 13.4f)
        assertEquals(
            TripTrack(listOf(listOf(rounded, track.segments[0][1]), track.segments[1])),
            Gpx.parse(Gpx.write(track)),
        )
    }

    @Test
    fun theTimeOfTheSatellitesIsKeptBesideThePhones() {
        val point = point(1_798_070_399_500, speed = null, accuracy = null).copy(satelliteTimeMs = 1_798_073_999_250)
        val text = Gpx.write(TripTrack(listOf(listOf(point))))
        assertContains(text, "<extensions><log:satellite-time>2026-12-24T00:59:59.250Z</log:satellite-time></extensions>")
        assertEquals(point, Gpx.parse(text).segments.single().single())
    }

    @Test
    fun aLogOfVersion6_1StaysTheSame() {
        val file = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Colmena" xmlns="http://www.topografix.com/GPX/1/1" xmlns:tpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v2" xmlns:log="urn:com.kasahiro.colmena:trip-log:1">
            <trk><trkseg>
            <trkpt lat="25.7616798" lon="-80.1917902"><time>2026-12-23T23:59:59.500Z</time><extensions><tpx:TrackPointExtension><tpx:speed>13.4</tpx:speed></tpx:TrackPointExtension><log:accuracy>5.0</log:accuracy></extensions></trkpt>
            </trkseg><trkseg>
            <trkpt lat="25.7617000" lon="-80.1918000"><time>2026-12-24T00:01:40Z</time></trkpt>
            </trkseg></trk></gpx>

        """.trimIndent()
        val expected = TripTrack(
            listOf(
                listOf(point(1_798_070_399_500, 25.7616798, -80.1917902, speed = 13.4f)),
                listOf(point(1_798_070_500_000, 25.7617, -80.1918, speed = null, accuracy = null)),
            ),
        )
        assertEquals(expected, Gpx.parse(file))
        assertEquals(file, Gpx.write(expected))
    }

    @Test
    fun usesTheFieldsOfTheStandard() {
        val text = Gpx.write(track)
        assertContains(
            text,
            """<trkpt lat="25.7616798" lon="-80.1917902"><time>2026-12-23T23:59:59.500Z</time><extensions>""" +
                "<tpx:TrackPointExtension><tpx:speed>13.4</tpx:speed></tpx:TrackPointExtension>" +
                "<log:accuracy>5.0</log:accuracy></extensions></trkpt>\n",
        )
        assertContains(text, """<trkpt lat="-0.0000012" lon="0.0000001"><time>""")
    }

    @Test
    fun aBrokenEndCostsOnlyTheLastPoint() {
        val whole = Gpx.write(track)
        for (length in whole.lastIndexOf("<trkpt")..<whole.lastIndexOf("</trkpt>") + "</trkpt>".length) {
            assertEquals(track.segments.first().size, Gpx.parse(whole.take(length)).segments.flatten().size)
        }
    }

    @Test
    fun aFileWithoutPointsIsAnEmptyTrack() {
        assertEquals(TripTrack(emptyList()), Gpx.parse(""))
        assertEquals(TripTrack(emptyList()), Gpx.parse(Gpx.START + Gpx.END))
    }

    @Test
    fun aBrokenPointIsSkipped() {
        val text = Gpx.write(track).replace("lat=\"25.7617000\"", "lat=\"\u0000\u0000\"")
        assertEquals(listOf(1, 1), Gpx.parse(text).segments.map { it.size })
    }
}
