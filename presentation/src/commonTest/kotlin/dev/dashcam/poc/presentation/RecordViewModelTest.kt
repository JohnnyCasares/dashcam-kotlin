package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.CoolRate
import dev.dashcam.poc.domain.CoolReason
import dev.dashcam.poc.domain.CoolState
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.MomentCause
import dev.dashcam.poc.domain.MomentState
import dev.dashcam.poc.domain.Moments
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus.Denied
import dev.dashcam.poc.domain.PermissionStatus.Granted
import dev.dashcam.poc.domain.PermissionStatus.PermanentlyDenied
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.Restart
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.domain.TripLogState
import dev.dashcam.poc.domain.Zoom
import dev.dashcam.poc.presentation.record.MomentUiState
import dev.dashcam.poc.presentation.record.RecordHint
import dev.dashcam.poc.presentation.record.RecordUiState
import dev.dashcam.poc.presentation.record.RecordUiState.NeedsPermission
import dev.dashcam.poc.presentation.record.RecordViewModel
import dev.dashcam.poc.presentation.record.dimPosition
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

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
        private val cleanup = videoCleanup(repository, settings, test.backgroundScope)
        val session = RecordingSession(
            recorder,
            repository,
            FakeBackgroundCapture,
            cleanup,
            settings.settings,
            test.backgroundScope,
            timeSource = test.testScheduler.timeSource,
        )
        val location = FakeLocationSource()
        private val tripLogger = tripLogger(session, settings, permissions, test.backgroundScope, location)
        val cool = MutableStateFlow<CoolState?>(null)
        var isExploredByTouch = false
        val coolStep = MutableStateFlow(CoolLevel.Normal)
        val moments = Moments(FakeMomentStore()) { throw it }
        val momentKeeper = momentKeeper(session, repository, cleanup, test.backgroundScope, moments)
        val moment get() = viewModel.moment.value
        val viewModel =
            RecordViewModel(session, permissions, settings, tripLogger, momentKeeper, cool, coolStep) { isExploredByTouch }
        val isDark get() = viewModel.isDark.value
        val state get() = viewModel.uiState.value
        val camera get() = assertIs<RecordUiState.Camera>(state)

        fun act(block: RecordViewModel.() -> Unit) {
            viewModel.block()
            test.runCurrent()
        }

        fun open() = act {
            onAppVisibleChanged(true)
            onInViewChanged(true)
        }

        private var recordedMs = 0L

        /** Passes the time while the camera delivers pictures. */
        fun record(ms: Long) {
            val end = recordedMs + ms
            while (recordedMs < end) {
                val step = minOf(1_000, end - recordedMs)
                recordedMs += step
                pass(step)
                recorder.progress(recordedMs)
                test.runCurrent()
            }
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
    fun aHotPhoneIsShownWithWhatIsDoneAboutIt() = viewModelTest {
        open()
        assertEquals(CoolLevel.Normal to null, camera.heat to camera.coolRate)
        act { cool.value = CoolState(CoolLevel.Hot, CoolReason.Status) }
        act { session.setAutomaticRate(15) }
        assertEquals(CoolLevel.Hot to CoolRate(15, isUsed = true), camera.heat to camera.coolRate)
        act { cool.value = null }
        assertEquals(CoolLevel.Normal, camera.heat)
    }

    @Test
    fun theHeatIsToldInOneSentence() {
        val later = CoolRate(15, isUsed = false)
        val now = CoolRate(15, isUsed = true)
        assertEquals("Phone is hot: 15 pictures per second", Strings.heat(CoolLevel.Hot, now))
        assertEquals("Phone is hot. The next recording uses 15 pictures per second", Strings.heat(CoolLevel.Hot, later))
        assertEquals("Phone is warm. 15 pictures per second until this recording ends", Strings.heat(CoolLevel.Warm, now))
        assertEquals(
            "15 pictures per second until this recording ends, because the phone was hot",
            Strings.heat(CoolLevel.Normal, now),
        )
        assertEquals(
            "Phone is very hot: 15 pictures per second. If you can stop: out of the sun, unplug it, darker screen",
            Strings.heat(CoolLevel.VeryHot, now),
        )
    }

    @Test
    fun itGoesDarkOnlyWhileRecording() = viewModelTest {
        open()
        act { goDark() }
        assertFalse(isDark)
        act { onRecordButton() }
        act { goDark() }
        assertTrue(isDark)
        record(600_000)
        assertTrue(isDark)
        act { lightUp() }
        assertFalse(isDark)
        act { goDark() }
        act { onRecordButton() }
        assertFalse(isDark)
        assertEquals(Notice.Saved(StopReason.User), camera.notice)
    }

    @Test
    fun byItselfItGoesDarkOnlyIfTheUserWantsThat() = viewModelTest {
        open()
        act { onRecordButton() }
        coolStep.value = CoolLevel.VeryHot
        record(600_000)
        assertFalse(isDark)
        coolStep.value = CoolLevel.Normal
        act { settings.settings.value = AppSettings(darkensScreen = true) }
        record(59_999)
        assertFalse(isDark)
        record(1)
        assertTrue(isDark)
    }

    @Test
    fun withAScreenReaderItNeverGoesDarkByItself() = viewModelTest {
        settings.settings.value = AppSettings(darkensScreen = true)
        isExploredByTouch = true
        open()
        act { onRecordButton() }
        record(600_000)
        assertFalse(isDark)
        act { goDark() }
        assertTrue(isDark)
    }

    /** The finger that goes back has already lit the page up. */
    @Test
    fun goingBackOnlyLightsUpTheDarkPage() = viewModelTest {
        open()
        act { onRecordButton() }
        record(5_000)
        assertFalse(viewModel.darkScreenTakesBack.value)
        act { goDark() }
        assertTrue(viewModel.darkScreenTakesBack.value)
        act { lightUp() }
        record(1_999)
        assertTrue(viewModel.darkScreenTakesBack.value)
        record(1)
        assertFalse(viewModel.darkScreenTakesBack.value)
    }

    @Test
    fun anEarlyPressCanBeTakenBack() = viewModelTest {
        recorder.openResult = null
        open()
        act { onRecordButton() }
        assertTrue(camera.isWaitingForCamera && camera.canStop)
        pass(1_000)
        act { onRecordButton() }
        assertEquals(Phase.Opening, camera.phase)
        assertFalse(camera.canStop)
        assertNull(camera.notice)
        assertNull(recorder.recordingWithAudio)
    }

    @Test
    fun aDoubleTapOnRecordDoesNotTakeAnEarlyPressBack() = viewModelTest {
        recorder.openResult = null
        open()
        act { onRecordButton() }
        pass(300)
        act { onRecordButton() }
        assertTrue(camera.isWaitingForCamera)
        pass(699)
        act { onRecordButton() }
        assertTrue(camera.isWaitingForCamera, "A second has not passed since the first press")
        pass(1)
        act { onRecordButton() }
        assertEquals(Phase.Opening, camera.phase, "Presses in between do not make it longer")
    }

    @Test
    fun aDoubleTapOnRecordDoesNotStopWhatHasJustBegun() = viewModelTest {
        open()
        act { onRecordButton() }
        assertTrue(camera.phase is Phase.Recording)
        pass(300)
        act { onRecordButton() }
        assertTrue(camera.phase is Phase.Recording)
        pass(700)
        act { onRecordButton() }
        assertEquals(Notice.Saved(StopReason.User), camera.notice)
    }

    @Test
    fun aMomentIsSavedAndToldForAWhile() = viewModelTest {
        open()
        act { saveMoment() }
        assertEquals(MomentUiState(), moment)
        act { onRecordButton() }
        record(65_000)
        act { saveMoment() }
        assertEquals(MomentUiState(MomentState.Saved(1 + 65_000)), moment)
        pass(5_000)
        assertEquals(MomentUiState(), moment)
    }

    @Test
    fun ifAllOfARecordingIsKeptTheUserCanDecideAgainstItOnce() = viewModelTest {
        settings.settings.value = AppSettings(clipLength = ClipLength.DoNotSplit)
        open()
        act { onRecordButton() }
        // Only counts from the next recording.
        settings.settings.value = AppSettings(clipLength = ClipLength.OneMinute)
        record(5_000)
        act { saveMoment() }
        assertEquals(MomentUiState(MomentState.Saved(1 + 5_000), asksAboutOneFile = true), moment, "Saved before any answer")
        assertTrue(moments.hasAny(1))
        act { takeBackOneFile() }
        assertEquals(MomentUiState(), moment)
        assertFalse(moments.hasAny(1))
        record(5_000)
        act { saveMoment() }
        act { keepOneFile() }
        assertEquals(MomentUiState(MomentState.Saved(1 + 10_000)), moment, "The time of the tap")
        record(5_000)
        act { saveMoment() }
        assertIs<MomentState.Saved>(moment.result)
        assertFalse(moment.asksAboutOneFile || moment.tellsAboutOneFile)
    }

    @Test
    fun theQuestionGoesWithTheRecording() = viewModelTest {
        settings.settings.value = AppSettings(clipLength = ClipLength.DoNotSplit)
        open()
        act { onRecordButton() }
        record(5_000)
        act { saveMoment() }
        assertTrue(moment.asksAboutOneFile)
        recorder.finish(FinishCause.SourceLost)
        pass(0)
        assertEquals(MomentUiState(tellsAboutOneFile = true), moment)
        assertTrue(moments.hasAny(1), "Kept without an answer, and explained")
        act { takeBackOneFile() }
        assertTrue(moments.hasAny(1), "Too late")
    }

    @Test
    fun ifAllOfARecordingWasKeptWithoutAskingTheUserIsToldUntilItIsRead() = viewModelTest {
        settings.settings.value = AppSettings(clipLength = ClipLength.DoNotSplit)
        open()
        act { onRecordButton() }
        record(5_000)
        act { momentKeeper.save(MomentCause.Button) }
        assertTrue(moment.tellsAboutOneFile)
        assertIs<MomentState.Saved>(moment.result)
        record(60_000)
        act { saveMoment() }
        assertTrue(moment.tellsAboutOneFile && !moment.asksAboutOneFile, "The first one needs the recording anyway")
        act { takeBackOneFile() }
        assertTrue(moments.hasAny(1))
        act { dismissOneFileNews() }
        assertFalse(moment.tellsAboutOneFile)
    }

    @Test
    fun withoutAnAnswerItStaysSavedAndIsExplained() = viewModelTest {
        settings.settings.value = AppSettings(clipLength = ClipLength.DoNotSplit)
        open()
        act { onRecordButton() }
        record(5_000)
        act { saveMoment() }
        assertTrue(moment.asksAboutOneFile && !moment.tellsAboutOneFile, "Not twice at the same time")
        act { closeOneFileQuestion() }
        assertTrue(moment.tellsAboutOneFile && moments.hasAny(1), "Not an answer")
        act { dismissOneFileNews() }
        assertFalse(moment.tellsAboutOneFile)
    }

    @Test
    fun aTapInTheNotificationTakesTheQuestionAway() = viewModelTest {
        settings.settings.value = AppSettings(clipLength = ClipLength.DoNotSplit)
        open()
        act { onRecordButton() }
        record(5_000)
        act { saveMoment() }
        assertTrue(moment.asksAboutOneFile)
        record(1_800_000)
        act { momentKeeper.save(MomentCause.Button) }
        assertTrue(moment.tellsAboutOneFile && !moment.asksAboutOneFile)
        act { takeBackOneFile() }
        assertTrue(moments.hasAny(1))
    }

    @Test
    fun aMomentOfARecordingThatIsNotRunningYetIsNeverLost() = viewModelTest {
        recorder.openResult = null
        settings.settings.value = AppSettings(clipLength = ClipLength.DoNotSplit)
        open()
        act { onRecordButton() }
        act { saveMoment() }
        assertEquals(MomentUiState(MomentState.Saving), moment)
        recorder.openResult = FakeVideoRecorder().openResult
        act { retryCamera() }
        recorder.openCamera(checkNotNull(recorder.lastConfig))
        pass(0)
        assertEquals(MomentUiState(MomentState.Saving, tellsAboutOneFile = true), moment)
        record(5_000)
        assertEquals(MomentUiState(MomentState.Saved(1), tellsAboutOneFile = true), moment)
    }

    @Test
    fun aRecordingThatStartsAgainCanBeStopped() = viewModelTest {
        open()
        act { onRecordButton() }
        recorder.finish(FinishCause.NothingAtLowRate, isReopening = true)
        pass(0)
        assertEquals(Phase.Starting, camera.phase)
        assertEquals(Restart.NoPictures, camera.restart)
        pass(1_000)
        act { onRecordButton() }
        assertNull(camera.restart)
        assertEquals(Notice.Saved(StopReason.User), camera.notice)
    }

    /** Records with both cameras until the storage has been looked at, so that the front one can be left out. */
    private fun Harness.recordWithBoth() {
        act { settings.settings.value = settings.settings.value.copy(cameraMode = CameraMode.FrontAndRear) }
        open()
        act { onRecordButton() }
        record(6_000)
        assertTrue(session.canGoOnWithRearOnly)
    }

    @Test
    fun withoutTheFrontCameraTheTimeGoesOnAndThePageSaysSo() = viewModelTest {
        recordWithBoth()
        recorder.isSlow = true
        act { session.goOnWithRearOnly(automaticRate = null) }
        assertEquals(Restart.VeryHot to 6_000L, camera.restart to camera.tripMs)
        assertTrue(camera.canStop)
        assertEquals("Going on with the rear camera", Strings.startingAgain(Restart.VeryHot))
        recorder.answer()
        pass(0)
        recorder.progress(1_000)
        pass(0)
        assertEquals(null to 7_000L, camera.restart to camera.tripMs)
        assertTrue(camera.isFrontCameraOff)
        assertIs<Notice.FrontCameraOff>(camera.notice)
        assertEquals("Front camera off, because the phone was very hot", Strings.recordingNotes(session.state.value, CoolLevel.Normal))

        act { dismissNotice() }
        assertTrue(camera.isFrontCameraOff, "Until the recording ends")
        act { onRecordButton() }
        assertFalse(camera.isFrontCameraOff)
    }

    @Test
    fun aDarkPageStaysDarkWithoutTheFrontCamera() = viewModelTest {
        recordWithBoth()
        act { goDark() }
        recorder.isSlow = true
        act { session.goOnWithRearOnly(automaticRate = null) }
        assertTrue(isDark)
        recorder.answer()
        pass(0)
        recorder.progress(1_000)
        pass(0)
        assertIs<Notice.FrontCameraOff>(camera.notice)
        assertTrue(isDark)
        // Everything else still lights it up.
        recorder.finish(FinishCause.SourceLost)
        pass(0)
        assertFalse(isDark)
    }

    @Test
    fun aDarkPageLightsUpIfTheTripEndsInstead() = viewModelTest {
        recordWithBoth()
        act { goDark() }
        recorder.isSlow = true
        act { session.goOnWithRearOnly(automaticRate = null) }
        assertTrue(isDark)
        pass(25_000)
        assertEquals(Notice.Saved(StopReason.CameraLost), session.state.value.notice)
        assertFalse(isDark)
    }

    @Test
    fun theTextsCountTheMissingSeconds() {
        assertTrue(Strings.notice(Notice.FrontCameraOff(3)).endsWith("until this recording ends. 3 seconds are missing."))
        assertTrue(Strings.notice(Notice.BothCamerasAgain(1)).endsWith("both cameras record again. 1 second is missing."))
        val notes = Strings.recordingNotes(SessionState(notice = Notice.BothCamerasAgain(15)), CoolLevel.Normal)
        assertEquals(Strings.notice(Notice.BothCamerasAgain(15)), notes)
        assertNull(Strings.recordingNotes(SessionState(notice = Notice.FrontCameraOff(3)), CoolLevel.Normal))
    }

    @Test
    fun aTouchStartsTheWaitingAgain() = viewModelTest {
        settings.settings.value = AppSettings(darkensScreen = true)
        open()
        act { onRecordButton() }
        record(50_000)
        // So short that nobody sees it in between.
        act {
            onTouch(true)
            onTouch(false)
        }
        record(59_999)
        assertFalse(isDark)
        act { onTouch(true) }
        record(120_000)
        assertFalse(isDark, "The finger is still there")
        act { onTouch(false) }
        record(60_000)
        assertTrue(isDark)
    }

    @Test
    fun aWarmPhoneGoesDarkAfterTenSeconds() = viewModelTest {
        settings.settings.value = AppSettings(darkensScreen = true)
        open()
        act { onRecordButton() }
        record(30_000)
        act { coolStep.value = CoolLevel.Warm }
        record(9_999)
        assertFalse(isDark)
        record(1)
        assertTrue(isDark)
        act { lightUp() }
        record(10_000)
        assertTrue(isDark)
    }

    @Test
    fun leavingThePageOrTheAppLightsItUp() = viewModelTest {
        settings.settings.value = AppSettings(darkensScreen = true)
        open()
        act { onRecordButton() }
        act { goDark() }
        act { onAppVisibleChanged(false) }
        assertFalse(isDark)
        act { goDark() }
        record(600_000)
        assertFalse(isDark, "Another app is in front")
        act { onAppVisibleChanged(true) }
        assertFalse(isDark)
        act { goDark() }
        assertTrue(isDark)
        act { onInViewChanged(false) }
        record(600_000)
        assertFalse(isDark, "Another page is in view")
    }

    @Test
    fun whatTheUserShouldKnowLightsItUp() = viewModelTest {
        open()
        act { onRecordButton() }
        act { goDark() }
        act { recorder.setMuted(true) }
        assertFalse(isDark, "The sound has changed")
        act { goDark() }
        recorder.finish(FinishCause.EncoderError)
        pass(0)
        assertFalse(isDark)
        assertEquals(Notice.Saved(StopReason.Error), camera.notice)
    }

    @Test
    fun theDimTextMovesEveryMinuteAndStaysOnTheScreen() {
        val places = (0L until 24 * 60).map(::dimPosition)
        places.zipWithNext().forEach { (before, after) -> assertTrue(abs(before.first - after.first) > 0.2f, "$before $after") }
        assertTrue(places.all { (x, y) -> x in -1f..1f && y in -1f..1f })
        // Not always in the same corner.
        assertEquals(4, places.take(10).distinctBy { (x, y) -> (x > 0) to (y > 0) }.size)
    }

    @Test
    fun mapsPermissionsToState() = viewModelTest(permissions(Denied, Denied)) {
        assertEquals(NeedsPermission(permanent = false), state)

        permissions.answer = permissions(PermanentlyDenied, Denied)
        act { requestPermissions() }
        assertEquals(NeedsPermission(permanent = true), state)

        permissions.answer = permissions(Granted, Denied)
        act { requestPermissions() }
        assertEquals(false, camera.isMicrophoneAllowed)

        permissions.answer = permissions()
        act { requestPermissions() }
        assertTrue(camera.isMicrophoneAllowed)
    }

    @Test
    fun cameraIsWantedOnlyWhenVisibleAndGranted() = viewModelTest(permissions(Denied, Denied)) {
        open()
        assertFalse(recorder.isOpen)

        permissions.answer = permissions()
        act { requestPermissions() }
        assertEquals(
            listOf(setOf(AppPermission.Camera, AppPermission.Microphone, AppPermission.Notifications)),
            permissions.requests,
        )
        assertTrue(recorder.isOpen)
        assertEquals(Phase.Ready, camera.phase)

        act { onAppVisibleChanged(false) }
        assertFalse(recorder.isOpen)
        act { requestPermissions() }
        assertFalse(recorder.isOpen)
    }

    @Test
    fun cameraStaysOnWhileSlidingToAndFro() = viewModelTest {
        open()
        repeat(3) {
            act { onInViewChanged(false) }
            pass(900)
            assertTrue(recorder.isOpen)
            act { onInViewChanged(true) }
            pass(5_000)
            assertTrue(recorder.isOpen)
        }

        act { onInViewChanged(false) }
        pass(1_000)
        assertFalse(recorder.isOpen)
        act { onInViewChanged(true) }
        assertTrue(recorder.isOpen)
    }

    @Test
    fun cameraIsOffAtOnceWhenTheAppIsHidden() = viewModelTest {
        open()
        act { onInViewChanged(false) }
        act { onAppVisibleChanged(false) }
        assertFalse(recorder.isOpen)

        pass(5_000)
        act { onAppVisibleChanged(true) }
        assertFalse(recorder.isOpen, "another page is in view")
    }

    @Test
    fun slidingAwayDoesNotStopTheRecording() = viewModelTest {
        open()
        act { onRecordButton() }
        act { onInViewChanged(false) }
        pass(2_000)
        assertIs<Phase.Recording>(camera.phase)

        act { onInViewChanged(true) }
        act { onRecordButton() }
        assertEquals(Phase.Ready, camera.phase)
    }

    @Test
    fun permissionGrantedInSettingsOpensCamera() = viewModelTest(permissions(PermanentlyDenied, Denied)) {
        act { openSettings() }
        assertEquals(1, permissions.settingsOpened)
        open()
        permissions.state = permissions()
        act { refreshPermissions() }
        assertEquals(Phase.Ready, camera.phase)
    }

    @Test
    fun recordButtonStartsAndStops() = viewModelTest {
        open()
        act { onRecordButton() }
        assertEquals(Phase.Recording(0, Sound.On, continuesInBackground = true), camera.phase)
        pass(1_000)
        act { onRecordButton() }
        assertEquals(Phase.Ready, camera.phase)
        assertEquals(Notice.Saved(StopReason.User), camera.notice)
    }

    @Test
    fun leavingTheScreenDoesNotStopTheRecording() = viewModelTest {
        open()
        act { onRecordButton() }
        act { onAppVisibleChanged(false) }
        assertIs<Phase.Recording>(camera.phase)
        assertTrue(recorder.isOpen)
    }

    @Test
    fun recordsWithoutSoundWhenMicrophoneIsMissing() = viewModelTest(permissions(Granted, Denied)) {
        open()
        act { onRecordButton() }
        assertEquals(false, recorder.recordingWithAudio)
        assertEquals(Phase.Recording(0, Sound.Unavailable, continuesInBackground = true), camera.phase)
    }

    @Test
    fun enablingSoundAsksOrOpensSettings() = viewModelTest(permissions(Granted, Denied)) {
        permissions.answer = permissions(Granted, PermanentlyDenied)
        act { setSound(true) }
        assertEquals(listOf(setOf(AppPermission.Microphone)), permissions.requests)
        assertEquals(0, permissions.settingsOpened)
        act { setSound(true) }
        assertEquals(1, permissions.requests.size)
        assertEquals(1, permissions.settingsOpened)
    }

    @Test
    fun normalSavedNoticeDisappearsByItself() = viewModelTest {
        open()
        act { onRecordButton() }
        pass(1_000)
        act { onRecordButton() }
        pass(3_999)
        assertEquals(Notice.Saved(StopReason.User), camera.notice)
        pass(1)
        assertNull(camera.notice)
    }

    @Test
    fun explanationStaysUntilDismissed() = viewModelTest {
        open()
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
        open()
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
        open()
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
        open()
        act { selectZoom(Zoom.Ratio(3f)) }
        assertEquals(Zoom.Ratio(3f), camera.zoom?.current)
        assertEquals(listOf(3f), recorder.zoomRatios)
        assertEquals(listOf<Zoom>(Zoom.Ratio(3f)), settings.savedZooms)
    }

    @Test
    fun pinchFollowsTheFingersAndSavesOnceAtItsEnd() = viewModelTest {
        open()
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
        open()
        act { onRecordButton() }
        act { selectZoom(Zoom.WideLens) }
        assertEquals(RecordHint.LensLocked, camera.hint)
        assertIs<Phase.Recording>(camera.phase)
        assertEquals(1, recorder.openCount)
        assertEquals(emptyList(), settings.savedZooms)

        pass(3_999)
        assertEquals(RecordHint.LensLocked, camera.hint)
        pass(1)
        assertNull(camera.hint)

        act { selectZoom(Zoom.WideLens) }
        act { dismissHint() }
        assertNull(camera.hint)
    }

    @Test
    fun wideLensHasNoPinchAndLocksTheNumbers() = viewModelTest {
        open()
        act { selectZoom(Zoom.WideLens) }
        assertEquals(Zoom.WideLens, camera.zoom?.current)
        assertEquals(2, recorder.openCount)
        act { onRecordButton() }
        act { onPinch(2f) }
        act { onPinchEnd() }
        act { selectZoom(Zoom.Ratio(1f)) }
        assertEquals(RecordHint.LensLocked, camera.hint)
        assertEquals(Zoom.WideLens, camera.zoom?.current)
        assertEquals(listOf<Zoom>(Zoom.WideLens), settings.savedZooms)
        assertEquals(emptyList(), recorder.zoomRatios)
    }

    // Sound

    @Test
    fun soundIsOffForTheWholeRecordingIfTurnedOffBefore() = viewModelTest {
        open()
        assertEquals(Sound.On, camera.sound)
        act { setSound(false) }
        assertFalse(camera.wantsSound)
        assertEquals(Sound.Off, camera.sound)
        act { onRecordButton() }
        assertEquals(false, recorder.recordingWithAudio)
        assertEquals(Sound.Off, camera.sound)

        act { setSound(true) }
        assertTrue(camera.wantsSound)
        assertEquals(Sound.Off, camera.sound)
        assertEquals(RecordHint.SoundFromNext, camera.hint)
        pass(4_000)
        assertNull(camera.hint)

        act { onRecordButton() }
        act { onRecordButton() }
        assertEquals(true, recorder.recordingWithAudio)
        assertEquals(Sound.On, camera.sound)
    }

    @Test
    fun soundCanBeTurnedOffAndOnWhileRecording() = viewModelTest {
        open()
        act { onRecordButton() }
        act { setSound(false) }
        assertEquals(Sound.Muted, camera.sound)
        act { setSound(true) }
        assertEquals(Sound.On, camera.sound)
        assertNull(camera.hint)
    }

    @Test
    fun turningSoundOffAgainTakesTheHintAway() = viewModelTest {
        open()
        act { setSound(false) }
        act { onRecordButton() }
        act { setSound(true) }
        act { setSound(false) }
        assertNull(camera.hint)
    }

    @Test
    fun soundWithoutPermissionIsAWarningOnlyIfWanted() = viewModelTest(permissions(microphone = Denied)) {
        open()
        assertEquals(Sound.Unavailable, camera.sound)
        act { onRecordButton() }
        assertEquals(Sound.Unavailable, camera.sound)
        pass(1_000)
        act { onRecordButton() }
        act { setSound(false) }
        assertEquals(Sound.Off, camera.sound)
        act { onRecordButton() }
        assertEquals(Sound.Off, camera.sound)
        assertEquals(emptyList(), permissions.requests)
    }

    @Test
    fun turningSoundOnAsksForThePermission() = viewModelTest(permissions(microphone = Denied)) {
        settings.settings.value = AppSettings(recordSound = false)
        open()
        act { setSound(true) }
        assertEquals(listOf(setOf(AppPermission.Microphone)), permissions.requests)
        assertFalse(camera.wantsSound)
        assertEquals(Sound.Off, camera.sound)

        permissions.answer = permissions()
        act { setSound(true) }
        assertTrue(camera.wantsSound)
        assertEquals(Sound.On, camera.sound)
    }

    @Test
    fun soundGoesOnWhenItWasAllowedInThePhonesSettings() =
        viewModelTest(permissions(microphone = PermanentlyDenied)) {
            settings.settings.value = AppSettings(recordSound = false)
            open()
            act { setSound(true) }
            assertEquals(1, permissions.settingsOpened)
            assertFalse(camera.wantsSound)

            // Back without having allowed it, and later allowed for another reason.
            act { refreshPermissions() }
            permissions.state = permissions()
            act { refreshPermissions() }
            assertFalse(camera.wantsSound)

            permissions.state = permissions(microphone = PermanentlyDenied)
            act { setSound(true) }
            permissions.state = permissions()
            act { refreshPermissions() }
            assertTrue(camera.wantsSound)
            assertEquals(Sound.On, camera.sound)
        }

    @Test
    fun theTripLogIsShownWhileRecording() = viewModelTest(permissions(location = Granted)) {
        settings.settings.value = AppSettings(logTrips = true)
        open()
        assertEquals(TripLogState.Off, camera.tripLog)
        act { onRecordButton() }
        assertEquals(TripLogState.Searching, camera.tripLog)
        pass(1_000)
        act { onRecordButton() }
        assertEquals(TripLogState.Off, camera.tripLog)
    }

    @Test
    fun theLocationIsNeverAskedForWithTheCamera() = viewModelTest(permissions(Denied, Denied)) {
        settings.settings.value = AppSettings(logTrips = true)
        act { requestPermissions() }
        assertFalse(AppPermission.Location in permissions.requests.single())
    }

    @Test
    fun theMicrophoneIsNotAskedForWithSoundOff() = viewModelTest(permissions(Denied, Denied)) {
        settings.settings.value = AppSettings(recordSound = false)
        act { requestPermissions() }
        assertEquals(listOf(setOf(AppPermission.Camera, AppPermission.Notifications)), permissions.requests)
    }
}
