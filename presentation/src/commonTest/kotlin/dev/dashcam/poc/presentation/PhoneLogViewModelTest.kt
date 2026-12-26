package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.BatteryUse
import dev.dashcam.poc.domain.PhoneDescription
import dev.dashcam.poc.domain.PhoneFigures
import dev.dashcam.poc.domain.PhoneLogCsv
import dev.dashcam.poc.domain.PhoneLogEvent
import dev.dashcam.poc.domain.PhoneLogRow
import dev.dashcam.poc.domain.RecordingSetup
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.domain.StreamSizes
import dev.dashcam.poc.presentation.gallery.LogFailure
import dev.dashcam.poc.presentation.gallery.LogRequest
import dev.dashcam.poc.presentation.gallery.PhoneLogViewModel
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
class PhoneLogViewModelTest {
    private val store = FakePhoneLogStore()
    private val sharing = FakePhoneLogSharing()
    private val dispatcher = UnconfinedTestDispatcher()
    private val head = PhoneLogCsv.head(PhoneDescription("Phone", "Android 16", "6.2"), RecordingSetup(AppSettings()), StreamSizes())

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun row(minute: Int, battery: Int, temperature: Float?) = PhoneLogCsv.row(
        PhoneLogRow(
            timeMs = minute * 60_000L,
            event = PhoneLogEvent.Regular,
            recordedMs = 0,
            sound = Sound.On,
            logsTrip = false,
            phone = PhoneFigures(batteryPercent = battery, temperature = temperature),
        ),
    )

    private fun logTest(block: suspend (PhoneLogViewModel) -> Unit) = runTest(dispatcher) {
        store.logs[1] = head + row(0, 80, 30f) + row(30, 70, null) + row(60, 60, 36.5f)
        store.logs[2] = head
        store.load()
        val logs = phoneLogs(FakeRecordingRepository(), MutableStateFlow(SessionState()), backgroundScope, store, sharing)
        block(PhoneLogViewModel(logs, dispatcher))
    }

    @Test
    fun showsBatteryAndTemperatureOverTime() = logTest { viewModel ->
        viewModel.load(1)
        val view = viewModel.uiState.value.view!!
        assertEquals(BatteryUse.PerHour(percent = 20.0, margin = 1.0), view.summary.batteryUse)
        assertEquals(listOf(80.0, 70.0, 60.0), view.batteryLevels.map { it.value })
        assertEquals(listOf(30.0, 36.5), view.temperatures.map { it.value })
    }

    @Test
    fun aLogWithoutRowsIsSaid() = logTest { viewModel ->
        viewModel.load(2)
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
        assertEquals(setOf(1L, 2L), store.logs.keys)
        viewModel.confirm()
        assertEquals(setOf(2L), store.logs.keys)
    }
}
