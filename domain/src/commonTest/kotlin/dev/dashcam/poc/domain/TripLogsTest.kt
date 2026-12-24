package dev.dashcam.poc.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TripLogsTest {
    private val repository = FakeRecordingRepository()
    private val store = FakeTripLogStore().apply {
        for (trip in 1L..2L) logs[trip] = TripTrack(listOf(listOf(point(trip))))
    }
    private val sharing = FakeTripLogSharing()
    private val session = MutableStateFlow(SessionState())
    private val problems = mutableListOf<Throwable>()

    private fun clip(id: String, trip: Long, isKept: Boolean = false) = recording(id).copy(tripId = trip, isKept = isKept)

    private fun logsTest(block: suspend TestScope.(TripLogs) -> Unit) = runTest {
        val logs = TripLogs(store, sharing, repository, session, backgroundScope, problems::add)
        runCurrent()
        block(logs)
    }

    private fun TestScope.list(vararg clips: Recording) {
        repository.recordings.value = clips.toList()
        runCurrent()
    }

    @Test
    fun aLogGoesWithTheLastVideoOfItsTrip() = logsTest {
        list(clip("a", 1), clip("b", 1), clip("c", 2))
        list(clip("b", 1, isKept = true), clip("c", 2))
        assertEquals(setOf(1L, 2L), store.logs.keys)
        list(clip("c", 2))
        assertEquals(setOf(2L), store.logs.keys)
        list()
        assertTrue(store.logs.isEmpty())
    }

    @Test
    fun theLogOfTheRunningTripIsNotFinished() = logsTest { logs ->
        session.value = SessionState(currentTripId = 2)
        runCurrent()
        assertEquals(setOf(1L), logs.finished.trips.value)
        assertEquals(store.logs[1], logs.finished.read(1))
        assertNull(logs.finished.read(2))
        session.value = SessionState()
        runCurrent()
        assertEquals(setOf(1L, 2L), logs.finished.trips.value)
        assertEquals(store.logs[2], logs.finished.read(2))
    }

    @Test
    fun nothingIsDeletedBeforeTheVideosAreKnown() = logsTest {
        assertEquals(2, store.logs.size)
    }

    @Test
    fun aVideoThatIsNotSavedYetCounts() = logsTest {
        repository.unlistedTrips = setOf(1)
        list(clip("c", 2))
        assertEquals(setOf(1L, 2L), store.logs.keys)
    }

    @Test
    fun unreadableStorageDeletesNothing() = logsTest {
        repository.tripIdsError = IllegalStateException("gone")
        list()
        assertEquals(setOf(1L, 2L), store.logs.keys)
        assertEquals(1, problems.size)
        repository.tripIdsError = null
        list(clip("c", 2))
        assertEquals(setOf(2L), store.logs.keys)
    }

    @Test
    fun theLogOfTheRunningTripStaysUntilItEnds() = logsTest {
        session.value = SessionState(currentTripId = 1)
        list(clip("c", 2))
        assertEquals(setOf(1L, 2L), store.logs.keys)
        session.value = SessionState()
        runCurrent()
        assertEquals(setOf(2L), store.logs.keys)
    }

    @Test
    fun copiesForOtherAppsAreDeletedAtLaunchAndWithALog() = logsTest { logs ->
        assertEquals(1, sharing.clearCount)
        logs.delete(1)
        assertEquals(2, sharing.clearCount)
        assertEquals(setOf(2L), store.logs.keys)
    }
}
