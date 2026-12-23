package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus.Denied
import dev.dashcam.poc.domain.PermissionStatus.Granted
import dev.dashcam.poc.domain.PermissionStatus.PermanentlyDenied
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.presentation.record.RecordUiState
import dev.dashcam.poc.presentation.record.RecordUiState.NeedsPermission
import dev.dashcam.poc.presentation.record.RecordViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RecordViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val recorder = FakeVideoRecorder()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private inner class Harness(private val test: TestScope, initial: PermissionState) {
        val permissions = FakePermissionGateway(initial)
        val session = RecordingSession(
            recorder,
            FakeRecordingRepository(),
            FakeBackgroundCapture,
            FakeSettingsRepository().settings,
            test.backgroundScope,
        )
        val viewModel = RecordViewModel(session, permissions)
        val state get() = viewModel.uiState.value
        val camera get() = assertIs<RecordUiState.Camera>(state)

        fun act(block: RecordViewModel.() -> Unit) {
            viewModel.block()
            test.runCurrent()
        }

        fun pass(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }
    }

    private fun viewModelTest(initial: PermissionState = permissions(), block: Harness.() -> Unit) =
        runTest(dispatcher) {
            val harness = Harness(this, initial)
            runCurrent()
            harness.block()
        }

    @Test
    fun mapsPermissionsToState() = viewModelTest(permissions(Denied, Denied)) {
        assertEquals(NeedsPermission(permanent = false), state)

        permissions.answer = permissions(PermanentlyDenied, Denied)
        act { requestPermissions() }
        assertEquals(NeedsPermission(permanent = true), state)

        permissions.answer = permissions(Granted, Denied)
        act { requestPermissions() }
        assertTrue(camera.micMissing)

        permissions.answer = permissions()
        act { requestPermissions() }
        assertFalse(camera.micMissing)
    }

    @Test
    fun cameraIsWantedOnlyWhenVisibleAndGranted() = viewModelTest(permissions(Denied, Denied)) {
        act { onVisibleChanged(true) }
        assertFalse(recorder.isOpen)

        permissions.answer = permissions()
        act { requestPermissions() }
        assertEquals(listOf(AppPermission.entries.toSet()), permissions.requests)
        assertTrue(recorder.isOpen)
        assertEquals(Phase.Ready, camera.phase)

        act { onVisibleChanged(false) }
        assertFalse(recorder.isOpen)
        act { requestPermissions() }
        assertFalse(recorder.isOpen)
    }

    @Test
    fun permissionGrantedInSettingsOpensCamera() = viewModelTest(permissions(PermanentlyDenied, Denied)) {
        act { openSettings() }
        assertEquals(1, permissions.settingsOpened)
        act { onVisibleChanged(true) }
        permissions.state = permissions()
        act { refreshPermissions() }
        assertEquals(Phase.Ready, camera.phase)
    }

    @Test
    fun recordButtonStartsAndStops() = viewModelTest {
        act { onVisibleChanged(true) }
        act { onRecordButton() }
        assertEquals(Phase.Recording(0, hasAudio = true, continuesInBackground = true), camera.phase)
        act { onRecordButton() }
        assertEquals(Phase.Ready, camera.phase)
        assertEquals(Notice.Saved(StopReason.User), camera.notice)
    }

    @Test
    fun leavingTheScreenDoesNotStopTheRecording() = viewModelTest {
        act { onVisibleChanged(true) }
        act { onRecordButton() }
        act { onVisibleChanged(false) }
        assertIs<Phase.Recording>(camera.phase)
        assertTrue(recorder.isOpen)
    }

    @Test
    fun recordsWithoutSoundWhenMicrophoneIsMissing() = viewModelTest(permissions(Granted, Denied)) {
        act { onVisibleChanged(true) }
        act { onRecordButton() }
        assertEquals(false, recorder.recordingWithAudio)
        assertEquals(Phase.Recording(0, hasAudio = false, continuesInBackground = true), camera.phase)
    }

    @Test
    fun enablingSoundAsksOrOpensSettings() = viewModelTest(permissions(Granted, Denied)) {
        permissions.answer = permissions(Granted, PermanentlyDenied)
        act { enableSound() }
        assertEquals(listOf(setOf(AppPermission.Microphone)), permissions.requests)
        assertEquals(0, permissions.settingsOpened)
        act { enableSound() }
        assertEquals(1, permissions.requests.size)
        assertEquals(1, permissions.settingsOpened)
    }

    @Test
    fun normalSavedNoticeDisappearsByItself() = viewModelTest {
        act { onVisibleChanged(true) }
        act { onRecordButton() }
        act { onRecordButton() }
        pass(3_999)
        assertEquals(Notice.Saved(StopReason.User), camera.notice)
        pass(1)
        assertNull(camera.notice)
    }

    @Test
    fun explanationStaysUntilDismissed() = viewModelTest {
        act { onVisibleChanged(true) }
        act { onRecordButton() }
        recorder.finish(FinishCause.EncoderError)
        pass(60_000)
        assertEquals(Phase.Ready, camera.phase)
        assertEquals(Notice.Saved(StopReason.Error), camera.notice)
        act { dismissNotice() }
        assertNull(camera.notice)
    }

    @Test
    fun failedCameraCanBeRetried() = viewModelTest {
        recorder.openResult = RecorderEvent.CameraFailed(CameraProblem.InUse)
        act { onVisibleChanged(true) }
        assertEquals(Phase.Failed(CameraProblem.InUse), camera.phase)
        recorder.openResult = RecorderEvent.CameraReady
        act { retryCamera() }
        assertEquals(Phase.Ready, camera.phase)
        assertEquals(2, recorder.openCount)
    }
}
