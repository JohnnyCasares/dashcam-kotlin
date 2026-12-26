package dev.dashcam.poc.data

import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileMomentStoreTest {
    private val parent = Files.createTempDirectory("marks").toFile()
    private val directory = File(parent, "moments")
    private val store = FileMomentStore(directory)

    @AfterTest
    fun cleanUp() {
        parent.deleteRecursively()
    }

    @Test
    fun linesAreAddedAndABrokenOneIsRepaired() = runBlocking {
        store.load()
        assertEquals(emptySet(), store.trips.value)
        store.append(TRIP, "a\n")
        File(directory, "$TRIP.csv").appendText("half a li")
        assertEquals("a\n", store.read(TRIP))
        store.append(TRIP, "b\n")
        assertEquals("a\nb\n", store.read(TRIP))
        assertEquals(setOf(TRIP), store.trips.value)
        assertEquals(setOf(TRIP), FileMomentStore(directory).apply { load() }.trips.value)
        assertTrue(store.delete(TRIP))
        assertNull(store.read(TRIP))
    }

    @Test
    fun whatCannotBeWrittenIsReported() = runBlocking<Unit> {
        directory.writeText("a file in its place")
        assertFailsWith<IOException> { store.append(TRIP, "a\n") }
        assertFailsWith<IOException> { store.load() }
    }

    private companion object {
        const val TRIP = 1_000L
    }
}
