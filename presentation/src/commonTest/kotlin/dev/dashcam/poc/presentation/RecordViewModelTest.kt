package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.DualLayout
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
import dev.dashcam.poc.domain.Zoom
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
        val settings = FakeSettingsRepository()
        private val repository = FakeRecordingRepository()
        val session = RecordingSession(
            recorder,
            repository,
            FakeBackgroundCapture,
            videoCleanup(repository, settings, test.backgroundScope),
            settings.settings,
            test.backgroundScope,
        )
        val viewModel = RecordViewModel(session, permissions, settings)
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
        val success = recorder.openResult
        recorder.openResult = RecorderEvent.CameraFailed(CameraProblem.InUse)
        act { onVisibleChanged(true) }
        assertEquals(Phase.Failed(CameraProblem.InUse), camera.phase)
        recorder.openResult = success
        act { retryCamera() }
        assertEquals(Phase.Ready, camera.phase)
        assertEquals(2, recorder.openCount)
    }

    @Test
    fun rearOnlyIsAWayOutWhenBothCamerasFail() = viewModelTest {
        val success = recorder.openResult
        settings.settings.value = AppSettings(cameraMode = CameraMode.FrontAndRear)
        recorder.openResult = RecorderEvent.CameraFailed(CameraProblem.FrontCamera)
        act { onVisibleChanged(true) }
        assertEquals(Phase.Failed(CameraProblem.FrontCamera), camera.phase)
        assertTrue(camera.canUseRearOnly)
        assertEquals(DualLayout.Inset, recorder.lastConfig?.dualLayout)

        recorder.openResult = success
        act { useRearOnly() }
        assertEquals(Phase.Ready, camera.phase)
        assertFalse(camera.canUseRearOnly)
        assertEquals(CameraMode.RearOnly, settings.settings.value.cameraMode)
        assertNull(recorder.lastConfig?.dualLayout)
        assertEquals(2, recorder.openCount)
    }

    @Test
    fun selectedZoomIsAppliedAndSaved() = viewModelTest {
        act { selectZoom(Zoom.Ratio(2f)) }
        assertNull(camera.zoom)
        act { onVisibleChanged(true) }
        act { selectZoom(Zoom.Ratio(3f)) }
        assertEquals(Zoom.Ratio(3f), camera.zoom?.current)
        assertEquals(listOf(3f), recorder.zoomRatios)
        assertEquals(listOf<Zoom>(Zoom.Ratio(3f)), settings.savedZooms)
    }

    @Test
    fun pinchFollowsTheFingersAndSavesOnceAtItsEnd() = viewModelTest {
        act { onVisibleChanged(true) }
        act { selectZoom(Zoom.Ratio(2f)) }
        act { onRecordButton() }
        act { onPinch(1.5f) }
        act { onPinch(0.5f) }
        act { onPinch(100f) }
        assertEquals(listOf(2f, 3f, 1.5f, 10f), recorder.zoomRatios)
        assertEquals(1, settings.savedZooms.size)
        act { onPinchEnd() }
        // Any other touch ends as well, without a pinch.
        act { onPinchEnd() }
        assertEquals(listOf<Zoom>(Zoom.Ratio(2f), Zoom.Ratio(10f)), settings.savedZooms)
        assertIs<Phase.Recording>(camera.phase)
    }

    @Test
    fun lensIsLockedWhileRecording() = viewModelTest {
        act { onVisibleChanged(true) }
        act { onRecordButton() }
        act { selectZoom(Zoom.WideLens) }
        assertTrue(camera.lensLocked)
        assertIs<Phase.Recording>(camera.phase)
        assertEquals(1, recorder.openCount)
        assertEquals(emptyList(), settings.savedZooms)

        pass(3_999)
        assertTrue(camera.lensLocked)
        pass(1)
        assertFalse(camera.lensLocked)

        act { selectZoom(Zoom.WideLens) }
        act { dismissLensLocked() }
        assertFalse(camera.lensLocked)
    }

    @Test
    fun wideLensHasNoPinchAndLocksTheNumbers() = viewModelTest {
        act { onVisibleChanged(true) }
        act { selectZoom(Zoom.WideLens) }
        assertEquals(Zoom.WideLens, camera.zoom?.current)
        assertEquals(2, recorder.openCount)
        act { onRecordButton() }
        act { onPinch(2f) }
        act { onPinchEnd() }
        act { selectZoom(Zoom.Ratio(1f)) }
        assertTrue(camera.lensLocked)
        assertEquals(Zoom.WideLens, camera.zoom?.current)
        assertEquals(listOf<Zoom>(Zoom.WideLens), settings.savedZooms)
        assertEquals(emptyList(), recorder.zoomRatios)
    }
}
