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

class FilePhoneLogStoreTest {
    private val parent = Files.createTempDirectory("logs").toFile()
    private val directory = File(parent, "phone-logs")
    private val store = FilePhoneLogStore(directory)
    private val file = File(directory, "$TRIP.csv")

    @AfterTest
    fun cleanUp() {
        parent.deleteRecursively()
    }

    @Test
    fun onlyTheFirstWriteBringsTheHead() = runBlocking {
        store.load()
        store.append(TRIP, "# head\n", "a\n")
        store.append(TRIP, "# other\n", "b\nc\n")
        assertEquals("# head\na\nb\nc\n", store.read(TRIP))
        assertEquals(setOf(TRIP), store.trips.value)
        assertEquals(setOf(TRIP), FilePhoneLogStore(directory).apply { load() }.trips.value)
        assertTrue(store.delete(TRIP))
        assertNull(store.read(TRIP))
        assertEquals(emptySet(), store.trips.value)
    }

    @Test
    fun aBrokenEndIsLeftOutAndRepaired() = runBlocking {
        for (rest in listOf("half a li", "\u0000".repeat(5_000), "é")) {
            store.append(TRIP, "# hé\n", "a\n")
            file.appendText(rest)
            assertEquals("# hé\na\n", store.read(TRIP))
            store.append(TRIP, "# hé\n", "b\n")
            assertEquals("# hé\na\nb\n", store.read(TRIP))
            store.delete(TRIP)
        }
    }

    @Test
    fun aFileWithoutAnyLineBeginsAgain() = runBlocking {
        directory.mkdirs()
        file.writeText("# he")
        store.append(TRIP, "# head\n", "a\n")
        assertEquals("# head\na\n", file.readText())
    }

    @Test
    fun whatCannotBeWrittenIsReported() = runBlocking<Unit> {
        directory.writeText("a file in its place")
        assertFailsWith<IOException> { store.append(TRIP, "# head\n", "a\n") }
    }

    private companion object {
        const val TRIP = 1_798_070_000_000
    }
}
