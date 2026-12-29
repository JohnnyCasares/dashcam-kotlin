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
class PhoneLogsTest {
    private class Sharing : PhoneLogSharing {
        val shared = mutableListOf<Pair<Long, String>>()
        var clearCount = 0

        override suspend fun share(tripId: Long, csv: String) {
            shared += tripId to csv
        }

        override suspend fun clear() {
            clearCount++
        }
    }

    private val repository = FakeRecordingRepository()
    private val store = FakePhoneLogStore().apply { for (trip in 1L..2L) logs[trip] = "log $trip\n" }
    private val sharing = Sharing()
    private val session = MutableStateFlow(SessionState())
    private val problems = mutableListOf<Throwable>()

    private fun logsTest(block: suspend TestScope.(PhoneLogs) -> Unit) = runTest {
        val logs = PhoneLogs(store, sharing, repository, session, backgroundScope, problems::add)
        runCurrent()
        block(logs)
    }

    private fun TestScope.list(vararg trips: Long) {
        repository.recordings.value = trips.map { recording("$it").copy(tripId = it) }
        runCurrent()
    }

    @Test
    fun aLogGoesWithTheLastVideoOfItsTrip() = logsTest {
        assertEquals(setOf(1L, 2L), store.logs.keys)
        list(1, 1, 2)
        list(1, 2)
        assertEquals(setOf(1L, 2L), store.logs.keys)
        list(2)
        assertEquals(setOf(2L), store.logs.keys)
    }

    @Test
    fun nothingGoesWhileItIsUnclearWhatIsLeft() = logsTest {
        repository.tripIdsError = IllegalStateException("gone")
        list()
        assertEquals(setOf(1L, 2L), store.logs.keys)
        assertEquals(1, problems.size)
        repository.tripIdsError = null
        session.value = SessionState(currentTripId = 1)
        list(3)
        assertEquals(setOf(1L), store.logs.keys, "The running trip has no video yet")
    }

    @Test
    fun theLogOfTheRunningTripIsNotFinished() = logsTest { logs ->
        session.value = SessionState(currentTripId = 2)
        runCurrent()
        assertEquals(setOf(1L), logs.finished.trips.value)
        assertEquals("log 1\n", logs.finished.read(1))
        assertNull(logs.finished.read(2))
        session.value = SessionState()
        runCurrent()
        assertEquals(setOf(1L, 2L), logs.finished.trips.value)
        assertEquals("log 2\n", logs.finished.read(2))
        assertNull(logs.finished.read(9))
    }

    @Test
    fun sharesTheFileAsItIs() = logsTest { logs ->
        assertEquals(1, sharing.clearCount, "What an earlier run has left")
        assertTrue(logs.share(1))
        assertEquals(listOf(1L to "log 1\n"), sharing.shared)
        assertFalse(logs.share(9))
        logs.delete(1)
        assertEquals(setOf(2L), store.logs.keys)
        assertEquals(2, sharing.clearCount)
    }
}
