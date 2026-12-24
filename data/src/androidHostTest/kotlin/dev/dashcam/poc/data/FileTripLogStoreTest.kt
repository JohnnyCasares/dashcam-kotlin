package dev.dashcam.poc.data

import dev.dashcam.poc.domain.Gpx
import dev.dashcam.poc.domain.TrackPoint
import dev.dashcam.poc.domain.TripTrack
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileTripLogStoreTest {
    private val parent = Files.createTempDirectory("logs").toFile()
    private val directory = File(parent, "trip-logs")
    private val store = FileTripLogStore(directory)
    private val file = File(directory, "$TRIP.gpx")

    @AfterTest
    fun cleanUp() {
        parent.deleteRecursively()
    }

    private fun points(vararg seconds: Int) =
        seconds.map { TrackPoint(1_798_070_000_000 + it * 1_000L, 25.0 + it / 1_000.0, -80.0, speed = 10f, accuracy = 5f) }

    private fun track(vararg segments: List<TrackPoint>) = TripTrack(segments.toList())

    /** Fails if the file is not complete. */
    private fun pointsInXml(): Int = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(file).getElementsByTagName("trkpt").length

    @Test
    fun theFileIsCompleteAfterEveryWrite() = runBlocking {
        store.append(TRIP, track(points(1, 2)), isContinued = false)
        assertEquals(2, pointsInXml())
        store.append(TRIP, track(points(3)), isContinued = true)
        assertEquals(3, pointsInXml())
        store.append(TRIP, track(points(60), points(120, 121)), isContinued = false)
        assertEquals(6, pointsInXml())
        assertEquals(track(points(1, 2, 3), points(60), points(120, 121)), store.read(TRIP))
    }

    @Test
    fun aBrokenEndIsRepairedByTheNextWrite() = runBlocking {
        store.append(TRIP, track(points(1, 2, 3)), isContinued = false)
        val whole = file.readBytes()
        val secondPointEnds = whole.decodeToString().split(Gpx.POINT_END).take(2).sumOf { it.length + Gpx.POINT_END.length }
        for (length in listOf(secondPointEnds, secondPointEnds + 30, whole.size - 40, whole.size - 1)) {
            // Lost power can also leave zeros.
            for (rest in listOf(ByteArray(0), ByteArray(5_000))) {
                file.writeBytes(whole.copyOf(length) + rest)
                val left = store.read(TRIP)!!.segments.single()
                assertTrue(left.size in 2..3)
                store.append(TRIP, track(points(9)), isContinued = false)
                assertEquals(left.size + 1, pointsInXml())
                assertEquals(track(left, points(9)), store.read(TRIP))
            }
        }
    }

    @Test
    fun aFileBrokenBeforeItsFirstPointBeginsAgain() = runBlocking {
        directory.mkdirs()
        for (rest in listOf("", Gpx.START.take(70), Gpx.START)) {
            file.writeText(rest)
            store.append(TRIP, track(points(1)), isContinued = true)
            assertEquals(1, pointsInXml())
        }
    }

    @Test
    fun knowsWhichTripsHaveALog() = runBlocking {
        assertNull(store.trips.value)
        store.load()
        assertEquals(emptySet(), store.trips.value)
        store.append(TRIP, track(points(1)), isContinued = false)
        assertEquals(setOf(TRIP), store.trips.value)
        File(directory, "notes.txt").writeText("")
        val restarted = FileTripLogStore(directory).apply { load() }
        assertEquals(setOf(TRIP), restarted.trips.value)
        assertTrue(restarted.delete(TRIP))
        assertFalse(file.exists())
        assertEquals(emptySet(), restarted.trips.value)
        assertTrue(restarted.delete(TRIP), "It is gone, which is what was asked for")
        assertNull(restarted.read(TRIP))
    }

    @Test
    fun whatCannotBeWrittenIsReported() = runBlocking<Unit> {
        directory.writeText("a file in its place")
        assertFailsWith<IOException> { store.append(TRIP, track(points(1)), isContinued = false) }
    }

    private companion object {
        const val TRIP = 1_798_070_000_000
    }
}
