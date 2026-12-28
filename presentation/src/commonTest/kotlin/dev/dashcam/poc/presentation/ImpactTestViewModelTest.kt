package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.AccelerationSensor
import dev.dashcam.poc.domain.ImpactCounts
import dev.dashcam.poc.domain.ImpactFigures
import dev.dashcam.poc.domain.ImpactLogCsv
import dev.dashcam.poc.domain.ImpactLogEvent
import dev.dashcam.poc.domain.ImpactLogRow
import dev.dashcam.poc.domain.PhoneDescription
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.presentation.gallery.ImpactReaction
import dev.dashcam.poc.presentation.gallery.ImpactTestView
import dev.dashcam.poc.presentation.gallery.ImpactTestViewModel
import dev.dashcam.poc.presentation.gallery.LogFailure
import dev.dashcam.poc.presentation.gallery.LogRequest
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
class ImpactTestViewModelTest {
    private val store = FakeImpactLogStore()
    private val sharing = FakeImpactLogSharing()
    private val dispatcher = UnconfinedTestDispatcher()
    private val head = ImpactLogCsv.head(PhoneDescription("Phone", "Android 16", "6.5"), AccelerationSensor("Sensor", 16f))
    private val hit = ImpactFigures(highest = 11.3f, changeOfSpeed = 19.6f, strongMs = 70)

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun row(timeMs: Long, event: ImpactLogEvent, counts: ImpactCounts = ImpactCounts(), figures: ImpactFigures? = null) =
        ImpactLogCsv.row(ImpactLogRow(timeMs, event, counts, figures))

    private val end = ImpactCounts(listenedMs = 60_000, values = 6_000, longestGapMs = 12, reactions = 1, nearly = 1)

    private fun logTest(block: suspend (ImpactTestViewModel) -> Unit) = runTest(dispatcher) {
        store.logs[1] = head + row(0, ImpactLogEvent.Start) +
            row(5_000, ImpactLogEvent.Nearly, figures = hit.copy(changeOfSpeed = 5f)) +
            row(9_000, ImpactLogEvent.Reaction, figures = hit) + "value,0,1.000,0.000,0.000\n" +
            row(60_000, ImpactLogEvent.End, end)
        store.logs[2] = head + row(0, ImpactLogEvent.Start) + row(0, ImpactLogEvent.Failed) + row(0, ImpactLogEvent.End)
        store.logs[3] = head
        store.load()
        val session = MutableStateFlow(SessionState())
        val logs = impactLogs(FakeRecordingRepository(), session, backgroundScope, store, sharing = sharing)
        block(ImpactTestViewModel(logs, dispatcher))
    }

    @Test
    fun showsWhenItWouldHaveReacted() = logTest { viewModel ->
        viewModel.load(1)
        assertEquals(ImpactTestView(listOf(ImpactReaction(9_000, hit)), end, hasFailed = false), viewModel.uiState.value.view)
        assertEquals("10:32:07: 11.3 g, speed changed by 20 km/h", Strings.reaction("10:32:07", hit))
        viewModel.load(2)
        assertEquals(ImpactTestView(emptyList(), ImpactCounts(), hasFailed = true), viewModel.uiState.value.view)
    }

    @Test
    fun aLogWithoutRowsIsSaid() = logTest { viewModel ->
        viewModel.load(3)
        assertNull(viewModel.uiState.value.view)
        assertEquals(LogFailure.Unreadable, viewModel.uiState.value.failure)
    }

    @Test
    fun sharesAndDeletesOnlyAfterTheUserAgreed() = logTest { viewModel ->
        viewModel.load(1)
        viewModel.ask(LogRequest.Share)
        assertTrue(sharing.shared.isEmpty())
        viewModel.confirm()
        assertEquals(listOf(store.logs[1]), sharing.shared)
        viewModel.ask(LogRequest.Delete)
        viewModel.cancel()
        assertEquals(setOf(1L, 2L, 3L), store.logs.keys)
        viewModel.ask(LogRequest.Delete)
        viewModel.confirm()
        assertEquals(setOf(2L, 3L), store.logs.keys)
    }

    @Test
    fun theQuestionBeforeDeletingNamesTheLogsThatGoToo() {
        fun text(tripLog: Boolean = false, phoneLog: Boolean = false, impactLog: Boolean = false) =
            Strings.logsGoToo(tripLog, phoneLog, impactLog)
        assertNull(text())
        assertEquals("The trip log is deleted too.", text(tripLog = true))
        assertEquals("The impact test is deleted too.", text(impactLog = true))
        assertEquals("The trip log and the battery log are deleted too.", text(tripLog = true, phoneLog = true))
        assertEquals(
            "The trip log, the battery log and the impact test are deleted too.",
            text(tripLog = true, phoneLog = true, impactLog = true),
        )
    }
}
