package dev.dashcam.poc.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CachedSearchTest {
    private val failures = mutableListOf<String?>()
    private val cache = CachedSearch<String> { failures += it.message }
    private var searches = 0

    private fun find(result: () -> String?) = cache.find {
        searches++
        result()
    }

    @Test
    fun searchesOnlyOnce() {
        assertEquals("lens", find { "lens" })
        assertEquals("lens", find { "other" })
        assertEquals(1, searches)
    }

    @Test
    fun findingNothingIsRememberedToo() {
        assertNull(find { null })
        assertNull(find { "lens" })
        assertEquals(1, searches)
    }

    @Test
    fun failureIsReportedAndTriedAgain() {
        assertNull(find { throw IllegalArgumentException("bad camera") })
        assertEquals("lens", find { "lens" })
        assertEquals("lens", find { null })
        assertEquals(2, searches)
        assertEquals(listOf<String?>("bad camera"), failures)
    }
}
