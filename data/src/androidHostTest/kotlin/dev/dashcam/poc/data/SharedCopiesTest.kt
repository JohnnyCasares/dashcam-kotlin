package dev.dashcam.poc.data

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SharedCopiesTest {
    private val parent = Files.createTempDirectory("copies").toFile()
    private val directory = File(parent, "shared")
    private val routes = CopyFolder(directory, ".gpx")
    private val batteries = CopyFolder(directory, "_battery.csv")

    @AfterTest
    fun cleanUp() {
        parent.deleteRecursively()
    }

    private fun names() = directory.list().orEmpty().toSet()

    @Test
    fun thereIsOneCopyOfEachKind() {
        assertEquals("route", routes.replace("a", "route").readText())
        batteries.replace("a", "battery")
        assertEquals(setOf("a.gpx", "a_battery.csv"), names())
        assertEquals("next", routes.replace("b", "next").readText())
        assertEquals(setOf("b.gpx", "a_battery.csv"), names())
    }

    @Test
    fun deletingOneKindKeepsTheOther() {
        routes.delete()
        routes.replace("a", "route")
        batteries.replace("a", "battery")
        batteries.delete()
        assertEquals(setOf("a.gpx"), names())
        routes.delete()
        assertEquals(emptySet(), names())
    }
}
