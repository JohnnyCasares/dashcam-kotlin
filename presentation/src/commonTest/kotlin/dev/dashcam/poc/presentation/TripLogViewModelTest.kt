package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.TrackPoint
import dev.dashcam.poc.domain.TripTrack
import dev.dashcam.poc.presentation.gallery.TripLogFailure
import dev.dashcam.poc.presentation.gallery.TripLogRequest
import dev.dashcam.poc.presentation.gallery.TripLogViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TripLogViewModelTest {
    private val store = FakeTripLogStore()
    private val sharing = FakeTripLogSharing()
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    /** Ten metres a second to the north. */
    private fun track(seconds: Int) = TripTrack(
        listOf((0..seconds).map { TrackPoint(it * 1_000L, 25.0 + it * 0.00009, -80.0, speed = 10f, accuracy = 3f) }),
    )

    private fun logTest(block: suspend (TripLogViewModel) -> Unit) = runTest(dispatcher) {
        store.logs[1] = track(seconds = 100)
        store.load()
        val logs = tripLogs(FakeRecordingRepository(), MutableStateFlow(SessionState()), backgroundScope, store, sharing)
        block(TripLogViewModel(logs, dispatcher))
    }

    @Test
    fun showsWhereTheTripWent() = logTest { viewModel ->
        viewModel.load(1)
        val view = viewModel.uiState.value.view!!
        assertEquals(1_000.0, view.summary.distanceMeters, absoluteTolerance = 10.0)
        assertEquals(1, view.route.size)
        store.logs[1] = track(seconds = 200)
        viewModel.load(1)
        assertEquals(2_000.0, viewModel.uiState.value.view!!.summary.distanceMeters, absoluteTolerance = 20.0)
    }

    @Test
    fun anotherTripNeverShowsThisLog() = logTest { viewModel ->
        viewModel.load(1)
        store.readError = IllegalStateException("broken")
        viewModel.load(2)
        val state = viewModel.uiState.value
        assertEquals(2, state.tripId)
        assertNull(state.view)
        assertEquals(TripLogFailure.Unreadable, state.failure)
        store.readError = null
        viewModel.load(1)
        assertNull(viewModel.uiState.value.failure)
    }

    @Test
    fun sharesOnlyAfterTheUserAgreed() = logTest { viewModel ->
        viewModel.load(1)
        viewModel.ask(TripLogRequest.Share)
        viewModel.cancel()
        viewModel.confirm()
        assertTrue(sharing.shared.isEmpty())
        viewModel.ask(TripLogRequest.Share)
        viewModel.confirm()
        assertEquals(listOf(track(seconds = 100)), sharing.shared)
        assertNull(viewModel.uiState.value.request)
    }

    @Test
    fun failuresAreSaid() = logTest { viewModel ->
        viewModel.load(1)
        sharing.error = IllegalStateException("no space")
        viewModel.ask(TripLogRequest.Share)
        viewModel.confirm()
        assertEquals(TripLogFailure.Share, viewModel.uiState.value.failure)
        store.deleteSucceeds = false
        viewModel.ask(TripLogRequest.Delete)
        assertNull(viewModel.uiState.value.failure)
        viewModel.confirm()
        assertEquals(TripLogFailure.Delete, viewModel.uiState.value.failure)
    }

    @Test
    fun deletesTheLog() = logTest { viewModel ->
        viewModel.load(1)
        viewModel.ask(TripLogRequest.Delete)
        assertEquals(setOf(1L), store.logs.keys)
        viewModel.confirm()
        assertTrue(store.logs.isEmpty())
    }
}
