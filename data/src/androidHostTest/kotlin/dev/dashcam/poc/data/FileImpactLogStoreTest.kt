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

class FileImpactLogStoreTest {
    private val parent = Files.createTempDirectory("logs").toFile()
    private val directory = File(parent, "impact-tests")
    private val store = FileImpactLogStore(directory)

    @AfterTest
    fun cleanUp() {
        parent.deleteRecursively()
    }

    @Test
    fun keepsWholeLinesAndKnowsTheSizeOfAllLogs() = runBlocking {
        assertEquals(0, store.sizeBytes())
        store.append(1, "# head\n", "a\n")
        store.append(1, "# head\n", "b\n")
        store.append(2, "# head\n", "c\n")
        assertEquals("# head\na\nb\n", store.read(1))
        assertEquals(20, store.sizeBytes())
        File(directory, "1.csv").appendText("half a li")
        assertEquals("# head\na\nb\n", store.read(1))
        assertTrue(store.delete(1))
        assertNull(store.read(1))
        assertEquals(9, store.sizeBytes())
    }

    @Test
    fun whatCannotBeWrittenIsReported() = runBlocking<Unit> {
        directory.writeText("a file in its place")
        assertFailsWith<IOException> { store.append(1, "# head\n", "a\n") }
    }
}
