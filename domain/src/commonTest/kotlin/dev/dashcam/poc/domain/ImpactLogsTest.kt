package dev.dashcam.poc.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ImpactLogsTest {
    private class Sharing : ImpactLogSharing {
        val shared = mutableListOf<Pair<Long, String>>()
        var clearCount = 0

        override suspend fun share(tripId: Long, log: String) {
            shared += tripId to log
        }

        override suspend fun clear() {
            clearCount++
        }
    }

    private val repository = FakeRecordingRepository()
    private val store = FakeImpactLogStore().apply { for (trip in 1L..2L) logs[trip] = "log $trip\n" }
    private val totals = FakeImpactTotals().apply { add(1_000, 1) }
    private val sharing = Sharing()
    private val problems = mutableListOf<Throwable>()

    private fun logsTest(source: AccelerationSource = FakeAccelerationSource(), block: suspend TestScope.(ImpactLogs) -> Unit) =
        runTest {
            val session = MutableStateFlow(SessionState())
            val logs = ImpactLogs(store, totals, sharing, source, repository, session, backgroundScope, problems::add)
            runCurrent()
            block(logs)
        }

    @Test
    fun aLogGoesWithTheLastVideoOfItsTripAndTheTotalsStay() = logsTest { logs ->
        for (trips in listOf(listOf(1L, 1L, 2L), listOf(1L, 2L), listOf(2L))) {
            repository.recordings.value = trips.map { recording("$it").copy(tripId = it) }
            runCurrent()
        }
        assertEquals(setOf(2L), logs.trips.value)
        assertEquals(ImpactTotals(1_000, 1), logs.totals.value)
        logs.clearTotals()
        assertEquals(ImpactTotals(), logs.totals.value)
        assertEquals(setOf(2L), logs.trips.value)
    }

    @Test
    fun sharesTheFileAsItIs() = logsTest { logs ->
        assertEquals(1, sharing.clearCount, "What an earlier run has left")
        assertTrue(logs.share(1))
        assertEquals(listOf(1L to "log 1\n"), sharing.shared)
        assertFalse(logs.share(9))
        assertNull(logs.read(9))
        assertTrue(logs.delete(1))
        assertEquals(setOf(2L), store.logs.keys)
        assertEquals(2, sharing.clearCount)
    }

    @Test
    fun isFullFromTheLimitOn() = logsTest { logs ->
        assertFalse(logs.isFull())
        store.otherBytes = ImpactTest.MAX_BYTES
        assertTrue(logs.isFull())
    }

    @Test
    fun onlyAPhoneWithASensorCanTest() {
        logsTest { assertTrue(it.canTest) }
        logsTest(FakeAccelerationSource(sensor = null)) { assertFalse(it.canTest) }
    }
}
