package dev.dashcam.poc.domain

import dev.dashcam.poc.domain.RecorderEvent.CameraFailed
import dev.dashcam.poc.domain.RecorderEvent.CameraReady
import dev.dashcam.poc.domain.RecorderEvent.CameraReopens
import dev.dashcam.poc.domain.RecorderEvent.ClipFinished
import dev.dashcam.poc.domain.RecorderEvent.ClipStarted
import dev.dashcam.poc.domain.RecorderEvent.Finished
import dev.dashcam.poc.domain.RecorderEvent.Progress
import dev.dashcam.poc.domain.RecorderEvent.Started
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingSessionTest {
    private val calls = mutableListOf<String>()
    private val recorder = FakeVideoRecorder(calls)
    private val repository = FakeRecordingRepository(calls)
    private val background = FakeBackgroundCapture(calls)
    private val settings = MutableStateFlow(AppSettings())
    private val zoomRange = ZoomCapabilities(min = 1f, max = 10f, hasWideLens = true)
    private val limits = RecordingLimits(
        minFreeToStart = 500,
        minFreeToContinue = 200,
        cleanBelow = 400,
        cleanUntil = 600,
        // 126 bytes in high quality.
        leastGain = 100.microseconds,
    )

    private val cleanupStore = FakeCleanupStore()
    private val now = Instant.parse("2026-12-23T12:00:00Z")

    private fun cleanup(scope: CoroutineScope) = VideoCleanup(
        repository,
        FakeSettingsRepository(settings),
        cleanupStore,
        scope,
        object : Clock {
            override fun now() = now
        },
        { TimeZone.UTC },
    )

    private inner class Harness(private val test: TestScope, limits: RecordingLimits) {
        val session = RecordingSession(
            recorder, repository, background, cleanup(test.backgroundScope), settings, test.backgroundScope, limits,
        )
        val phase get() = session.state.value.phase
        val notice get() = session.state.value.notice
        val zoom get() = session.state.value.zoom?.current

        fun settle() = test.runCurrent()

        fun pass(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        fun emit(event: RecorderEvent) {
            recorder.emit(event)
            settle()
        }

        fun progress(durationMs: Long, sound: RecordedSound = RecordedSound.On) =
            emit(Progress(DRAFT, durationMs, sound))

        fun wantSound(value: Boolean) {
            settings.value = settings.value.copy(recordSound = value)
            settle()
        }

        fun wanted(value: Boolean) {
            session.setCameraWanted(value)
            settle()
        }

        fun appVisible(value: Boolean) {
            session.setAppVisible(value)
            settle()
        }

        /** Home, another app or the screen going off: both inputs change. */
        fun leaveApp() {
            session.setAppVisible(false)
            wanted(false)
        }

        fun returnToApp() {
            session.setAppVisible(true)
            wanted(true)
        }

        fun choose(quality: VideoQuality) {
            settings.value = settings.value.copy(videoQuality = quality)
            settle()
        }

        fun zoom(zoom: Zoom) {
            session.setZoom(zoom)
            settle()
        }

        fun start(canRecordSound: Boolean = true) {
            session.start(canRecordSound)
            settle()
        }

        fun stop() {
            session.stop()
            settle()
        }

        fun toReady() {
            wanted(true)
            emit(CameraReady(zoomRange))
            assertEquals(Phase.Ready, phase)
        }

        fun toStarting() {
            toReady()
            start()
            assertEquals(Phase.Starting, phase)
        }

        fun toRecording() {
            toStarting()
            emit(Started(DRAFT, RecordedSound.On))
            assertEquals(recording(0), phase)
        }

        fun toStopping() {
            toRecording()
            stop()
            assertEquals(Phase.Stopping(StopReason.User, 0), phase)
        }
    }

    private fun sessionTest(
        limits: RecordingLimits = this.limits,
        block: suspend Harness.() -> Unit,
    ) = runTest {
        val harness = Harness(this, limits)
        runCurrent()
        harness.block()
    }

    // Opening the camera

    @Test
    fun aCameraThatIsOpenedAgainIsNotReady() = sessionTest {
        toReady()
        emit(CameraReopens)
        assertEquals(Phase.Opening, phase)
        assertEquals(null, zoom)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(1, recorder.openCount)
        assertEquals(emptyList(), recorder.started)
    }

    /** Who presses without looking must not be left without a recording. */
    @Test
    fun aPressWhileTheCameraIsOpenedAgainCounts() = sessionTest {
        toReady()
        emit(CameraReopens)
        assertEquals(Phase.Opening, phase)
        start()
        assertEquals(Phase.Starting, phase)
        assertEquals(emptyList(), recorder.started)
        emit(CameraReady(zoomRange))
        assertEquals(listOf(DRAFT to true), recorder.started)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun everyAttemptToOpenHasItsOwnTime() = sessionTest {
        wanted(true)
        pass(14_000)
        emit(CameraReopens)
        pass(14_000)
        assertEquals(Phase.Opening, phase)
        pass(1_000)
        assertEquals(Phase.Failed(CameraProblem.Timeout), phase)
    }

    @Test
    fun aStartWaitsForTheCamera() = sessionTest {
        toReady()
        // Pressed in the moment before the session knows.
        recorder.emit(CameraReopens)
        session.start(canRecordSound = true)
        settle()
        assertEquals(Phase.Starting, phase)
        assertEquals(emptyList(), recorder.started)
        // Longer than a start may take otherwise.
        pass(14_000)
        zoom(Zoom.Ratio(3f))
        assertEquals(Phase.Starting, phase)
        recorder.zoomRatios.clear()
        emit(CameraReady(zoomRange))
        assertEquals(listOf(DRAFT to true), recorder.started)
        assertEquals(listOf(3f), recorder.zoomRatios)
        emit(Started(DRAFT, RecordedSound.On))
        assertEquals(recording(0), phase)
    }

    @Test
    fun aStartThatWaitsLearnsThatTheWideLensDoesNotWork() = sessionTest {
        toReady()
        zoom(Zoom.WideLens)
        emit(CameraReady(zoomRange))
        assertEquals(Zoom.WideLens, zoom)
        recorder.emit(CameraReopens)
        start()
        emit(CameraReady(zoomRange.copy(hasWideLens = false)))
        assertEquals(Zoom.Ratio(1f), zoom)
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun aStartThatWaitsInVainFails() = sessionTest {
        fun startWhileReopening() {
            recorder.emit(CameraReopens)
            session.start(canRecordSound = true)
            settle()
        }
        toReady()
        startWhileReopening()
        pass(15_000)
        assertEquals(Phase.Failed(CameraProblem.Timeout), phase)
        assertEquals(listOf(DRAFT), repository.discarded)
        assertEquals(1, background.releaseCount)

        session.retry()
        emit(CameraReady(zoomRange))
        startWhileReopening()
        emit(CameraFailed(CameraProblem.Unknown))
        assertEquals(Phase.Failed(CameraProblem.Unknown), phase)
        assertEquals(2, background.releaseCount)
        assertEquals(emptyList(), recorder.started)
    }

    @Test
    fun aStartThatWasTooEarlyIsNotSavedButTheCameraComesBack() = sessionTest {
        toStarting()
        // The recorder has no camera any more, but was already asked to record.
        recorder.emit(CameraReopens)
        emit(Finished(DRAFT, FinishCause.SourceLost))
        assertEquals(Phase.Opening, phase)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun aStartCancelledWhileItWaitsLeavesTheCameraOpening() = sessionTest {
        toReady()
        recorder.emit(CameraReopens)
        session.start(canRecordSound = true)
        settle()
        stop()
        assertEquals(Phase.Opening, phase)
        assertEquals(1, background.releaseCount)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(emptyList(), recorder.started)
    }

    @Test
    fun aCameraOpenedAgainAfterARecordingIsNoFailure() = sessionTest {
        toRecording()
        // No picture ever came.
        pass(5_000)
        assertEquals(Phase.Stopping(StopReason.CameraLost, 0), phase)
        recorder.emit(CameraReopens)
        emit(Finished(DRAFT, FinishCause.NoData))
        assertEquals(Phase.Opening, phase)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun aRecordingThatEndsByItselfWhileTheCameraReopens() = sessionTest {
        toRecording()
        recorder.emit(CameraReopens)
        emit(Finished(DRAFT, FinishCause.SourceLost))
        assertEquals(Phase.Opening, phase)
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
    }

    @Test
    fun aCameraNobodyWantsAnyMoreIsNotOpenedAgain() = sessionTest {
        toRecording()
        leaveApp()
        recorder.emit(CameraReopens)
        emit(Finished(DRAFT, FinishCause.NoData))
        assertEquals(Phase.CameraOff, phase)
        returnToApp()
        assertEquals(Phase.Opening, phase)
        assertEquals(2, recorder.openCount)
    }

    @Test
    fun opensCameraWhenWanted() = sessionTest {
        assertEquals(Phase.CameraOff, phase)
        wanted(true)
        assertEquals(Phase.Opening, phase)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(1, recorder.openCount)
        pass(60_000)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun openingFailureClosesCameraAndCanBeRetried() = sessionTest {
        wanted(true)
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
        assertEquals(1, recorder.closeCount)

        session.retry()
        settle()
        assertEquals(Phase.Opening, phase)
        assertEquals(2, recorder.openCount)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun openingTimesOutAfterFifteenSeconds() = sessionTest {
        wanted(true)
        pass(14_999)
        assertEquals(Phase.Opening, phase)
        pass(1)
        assertEquals(Phase.Failed(CameraProblem.Timeout), phase)
        assertEquals(1, recorder.closeCount)
    }

    @Test
    fun leavingClosesCameraFromOpeningReadyAndFailed() = sessionTest {
        wanted(true)
        wanted(false)
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, recorder.closeCount)

        toReady()
        wanted(false)
        assertEquals(Phase.CameraOff, phase)
        assertEquals(2, recorder.closeCount)

        wanted(true)
        emit(CameraFailed(CameraProblem.Unknown))
        assertEquals(3, recorder.closeCount)
        wanted(false)
        assertEquals(Phase.CameraOff, phase)
        assertEquals(4, recorder.closeCount)
        pass(60_000)
        assertEquals(Phase.CameraOff, phase)
    }

    @Test
    fun cameraFailureWhileReady() = sessionTest {
        toReady()
        emit(CameraFailed(CameraProblem.Disabled))
        assertEquals(Phase.Failed(CameraProblem.Disabled), phase)
        assertEquals(1, recorder.closeCount)
    }

    // Starting

    @Test
    fun recordsAndSavesOnce() = sessionTest {
        toReady()
        start(canRecordSound = false)
        assertEquals(listOf(DRAFT to false), recorder.started)
        emit(Started(DRAFT, RecordedSound.NoTrack))
        assertEquals(recording(0, Sound.Unavailable), phase)
        progress(1_500, RecordedSound.NoTrack)
        assertEquals(recording(1_500, Sound.Unavailable), phase)
        stop()
        assertEquals(Phase.Stopping(StopReason.User, 1_500), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.Saved(StopReason.User), notice)
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(0, recorder.closeCount)
        pass(60_000)
        assertEquals(Phase.Ready, phase)
        assertEquals(listOf(DRAFT), repository.committed)
    }

    @Test
    fun startIsVisibleAtOnceAndDoubleStartMakesOneDraft() = sessionTest {
        toReady()
        session.start(true)
        assertEquals(Phase.Starting, phase)
        session.start(true)
        settle()
        emit(Started(DRAFT, RecordedSound.On))
        start()
        assertEquals(1, repository.draftCount)
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun startClearsNoticeAndIsIgnoredUnlessReady() = sessionTest {
        start()
        assertEquals(Phase.CameraOff, phase)
        repository.free = 0
        toReady()
        start()
        assertEquals(Notice.StorageLowCannotStart(), notice)
        repository.free = Long.MAX_VALUE
        session.start(true)
        assertNull(notice)
        assertEquals(Phase.Starting, phase)
    }

    @Test
    fun lowStoragePreventsStart() = sessionTest {
        repository.free = 499
        toReady()
        start()
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.StorageLowCannotStart(), notice)
        assertEquals(0, repository.draftCount)
        assertEquals(0, recorder.started.size)

        repository.free = 500
        start()
        assertEquals(Phase.Starting, phase)
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun unavailableStoragePreventsStart() = sessionTest {
        toReady()
        repository.draftError = IllegalStateException("no storage")
        start()
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.StorageUnavailable(), notice)

        repository.draftError = null
        repository.freeError = IllegalStateException("no storage")
        start()
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.StorageUnavailable(), notice)
        assertEquals(0, recorder.started.size)
    }

    @Test
    fun stopBeforeRecorderStartedDiscardsDraft() = sessionTest {
        repository.draftGate = CompletableDeferred()
        toReady()
        start()
        stop()
        assertEquals(Phase.Ready, phase)
        repository.draftGate?.complete(Unit)
        settle()
        assertEquals(listOf(DRAFT), repository.discarded)
        assertEquals(0, recorder.started.size)
        assertEquals(0, recorder.stopCount)
        pass(60_000)
        assertEquals(Phase.Ready, phase)
        assertNull(notice)
    }

    @Test
    fun stopAfterRecorderStartedWaitsForFile() = sessionTest {
        toStarting()
        stop()
        assertEquals(Phase.Stopping(StopReason.User, 0), phase)
        assertEquals(1, recorder.stopCount)
        repository.commitKeepsFile = false
        emit(Finished(DRAFT, FinishCause.NoData))
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.NotSaved(StopReason.User), notice)
    }

    @Test
    fun cameraFailureWhileStarting() = sessionTest {
        toStarting()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Stopping(StopReason.CameraLost, 0), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.SourceLost))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
    }

    @Test
    fun cameraFailureBeforeRecorderStartedFailsAtOnce() = sessionTest {
        repository.draftGate = CompletableDeferred()
        toReady()
        start()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
        assertEquals(1, recorder.closeCount)
        assertEquals(0, background.releaseCount)
        repository.draftGate?.complete(Unit)
        settle()
        assertEquals(listOf(DRAFT), repository.discarded)
        assertEquals(0, recorder.started.size)
        pass(60_000)
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
    }

    @Test
    fun startTimesOutWhenRecorderNeverReports() = sessionTest {
        toStarting()
        pass(4_999)
        assertEquals(Phase.Starting, phase)
        pass(1)
        assertEquals(Phase.Stopping(StopReason.Error, 0), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.EncoderError))
        assertEquals(Notice.Saved(StopReason.Error), notice)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun startTimesOutWhenStorageHangs() = sessionTest {
        repository.freeGate = CompletableDeferred()
        toReady()
        start()
        pass(5_000)
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.StorageUnavailable(), notice)
        repository.freeGate?.complete(Unit)
        settle()
        assertEquals(0, recorder.started.size)
    }

    // Permission to continue in the background

    @Test
    fun permitIsTakenBeforeRecordingAndReturnedLast() = sessionTest {
        toReady()
        start(canRecordSound = false)
        assertEquals(listOf("createDraft", "acquire", "recorder.start"), calls)
        assertEquals(listOf(false), background.acquiredWithAudio)
        emit(Started(DRAFT, RecordedSound.NoTrack))
        leaveApp()
        stop()
        assertEquals(0, background.releaseCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(listOf("commit", "closeCamera", "release"), calls.drop(3))
        assertEquals(Phase.CameraOff, phase)
    }

    @Test
    fun permitIsReturnedOnlyAfterTheFileIsSaved() = sessionTest {
        repository.commitGate = CompletableDeferred()
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(0, background.releaseCount)
        repository.commitGate?.complete(Unit)
        settle()
        assertEquals(1, background.releaseCount)
    }

    @Test
    fun recordingContinuesWhenTheAppIsLeft() = sessionTest {
        toRecording()
        leaveApp()
        progress(3_000)
        assertEquals(recording(3_000), phase)
        assertEquals(0, recorder.closeCount)
        assertEquals(0, recorder.stopCount)

        returnToApp()
        progress(4_000)
        assertEquals(recording(4_000), phase)
        assertEquals(1, recorder.openCount)

        leaveApp()
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, recorder.closeCount)
        assertEquals(Notice.Saved(StopReason.User), notice)
        returnToApp()
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun withoutPermitRecordingStopsWhenTheAppIsLeft() = sessionTest {
        background.isAvailable = false
        toStarting()
        emit(Started(DRAFT, RecordedSound.On))
        assertEquals(recording(0, continuesInBackground = false), phase)
        progress(3_000)
        leaveApp()
        assertEquals(Phase.Stopping(StopReason.Background, 3_000), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.CameraOff, phase)
        assertEquals(Notice.Saved(StopReason.Background), notice)
        assertEquals(1, background.releaseCount)
    }

    @Test
    fun otherScreensDoNotStopRecordingEvenWithoutPermit() = sessionTest {
        background.isAvailable = false
        toStarting()
        wanted(false)
        assertEquals(Phase.Starting, phase)
        emit(Started(DRAFT, RecordedSound.On))
        progress(2_000)
        assertEquals(recording(2_000, continuesInBackground = false), phase)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, recorder.closeCount)
    }

    @Test
    fun leavingBeforeThePermitIsGrantedCancels() = sessionTest {
        repository.freeGate = CompletableDeferred()
        toReady()
        start()
        leaveApp()
        assertEquals(Phase.CameraOff, phase)
        assertEquals(Notice.NotSaved(StopReason.Background), notice, "Nobody sees the page any more")
        repository.freeGate?.complete(Unit)
        settle()
        assertEquals(0, repository.draftCount)
        assertEquals(0, background.acquiredWithAudio.size)
        assertEquals(0, background.releaseCount)
    }

    @Test
    fun cancellingWhileThePermitIsRequestedReturnsItOnce() {
        val cancellations = mapOf<String, Harness.() -> Unit>(
            "stop" to { stop() },
            "camera" to { emit(CameraFailed(CameraProblem.InUse)) },
        )
        cancellations.forEach { (name, cancel) ->
            calls.clear()
            recorder.started.clear()
            background.releaseCount = 0
            background.gate = CompletableDeferred()
            sessionTest {
                toReady()
                start()
                cancel()
                assertEquals("discard", calls[2], name)
                assertEquals(0, background.releaseCount, name)
                assertNull(notice, name)
                background.gate?.complete(Unit)
                settle()
                assertEquals(1, background.releaseCount, name)
                assertEquals(0, recorder.started.size, name)
            }
        }
    }

    @Test
    fun leavingWhileThePermitIsRequestedWaitsForTheAnswer() {
        listOf(true, false).forEach { isGranted ->
            recorder.started.clear()
            background.releaseCount = 0
            background.isAvailable = isGranted
            background.gate = CompletableDeferred()
            sessionTest {
                toReady()
                start()
                leaveApp()
                assertEquals(Phase.Starting, phase)
                background.gate?.complete(Unit)
                settle()
                if (isGranted) {
                    emit(Started("draft${repository.draftCount}", RecordedSound.On))
                    assertEquals(recording(0), phase)
                } else {
                    assertEquals(emptyList(), recorder.started)
                    assertEquals(Notice.NotSaved(StopReason.Background), notice)
                    assertEquals(Phase.CameraOff, phase)
                    assertEquals(1, background.releaseCount)
                }
            }
        }
    }

    @Test
    fun aStartWhileTheCameraOpensWaitsForItAlsoBehindAnotherApp() = sessionTest {
        wanted(true)
        start()
        assertEquals(Phase.Starting, phase)
        assertEquals(1, background.acquiredWithAudio.size)
        leaveApp()
        pass(14_000)
        assertEquals(emptyList(), recorder.started)
        emit(CameraReady(zoomRange))
        assertEquals(listOf(DRAFT to true), recorder.started)
        emit(Started(DRAFT, RecordedSound.On))
        assertEquals(recording(0), phase)
        assertEquals(1, recorder.openCount)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(1, background.releaseCount)
    }

    @Test
    fun aStartWhoseCameraFailsBehindAnotherAppIsTold() = sessionTest {
        wanted(true)
        start()
        leaveApp()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Notice.NotSaved(StopReason.CameraLost), notice)
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, background.releaseCount)
    }

    @Test
    fun aStartWhoseCameraFailsOnAnotherPageIsTold() = sessionTest {
        wanted(true)
        start()
        wanted(false)
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Notice.NotSaved(StopReason.CameraLost), notice)
        assertEquals(Phase.CameraOff, phase)
    }

    /** The camera stays wanted for a moment after the page was left. */
    @Test
    fun aFailedStartIsToldWhenItsPageIsLeftRightAfter() = sessionTest {
        wanted(true)
        start()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
        assertNull(notice, "The page tells it")
        wanted(false)
        assertEquals(Notice.NotSaved(StopReason.CameraLost), notice)

        // Without a start there is nothing to tell.
        session.dismissNotice()
        wanted(true)
        emit(CameraFailed(CameraProblem.InUse))
        wanted(false)
        assertNull(notice)
    }

    @Test
    fun itCanBeStoppedAsSoonAsItSaysThatItStarts() = sessionTest {
        wanted(true)
        assertFalse(session.state.value.canStop)
        start()
        assertTrue(session.state.value.isWaitingForCamera && session.state.value.canStop)
        emit(CameraReady(zoomRange))
        assertFalse(session.state.value.canStop, "It takes no time any more")
        emit(Started(DRAFT, RecordedSound.On))
        assertTrue(session.state.value.canStop)
        stop()
        assertFalse(session.state.value.canStop)
    }

    @Test
    fun aStartWhileTheCameraOpensCanBeTakenBack() = sessionTest {
        wanted(true)
        start()
        stop()
        assertEquals(Phase.Opening, phase)
        assertNull(notice)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(emptyList(), recorder.started)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun aStartWhileTheCameraReopensForAHotPhoneIsNotLost() = sessionTest {
        toReady()
        automatic(15)
        assertEquals(Phase.Opening, phase)
        start()
        emit(CameraReady(zoomRange, picturesPerSecond = 15))
        assertEquals(1, recorder.started.size)
        emit(Started(DRAFT, RecordedSound.On))
        assertEquals(recording(0), phase)
        assertEquals(CoolRate(15, isUsed = true), coolRate)
    }

    @Test
    fun lateReleaseOfACancelledAttemptDoesNotTakeTheNextPermit() = sessionTest {
        val firstGate = CompletableDeferred<Unit>()
        background.gate = firstGate
        toReady()
        start()
        stop()
        assertEquals(Phase.Ready, phase)
        background.gate = null
        start()
        assertEquals(1, background.acquiredWithAudio.size)
        firstGate.complete(Unit)
        settle()
        assertEquals(listOf("release", "acquire", "recorder.start"), calls.takeLast(3))
        emit(Started("draft2", RecordedSound.On))
        assertEquals(recording(0), phase)
    }

    @Test
    fun permitRequestThatNeverReturnsEndsTheAttempt() = sessionTest {
        background.gate = CompletableDeferred()
        toReady()
        start()
        pass(5_000)
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.NotSaved(StopReason.Error), notice)
        assertEquals(listOf(DRAFT), repository.discarded)
    }

    @Test
    fun slowStorageDoesNotShortenTheTimeForThePermit() = sessionTest {
        repository.freeGate = CompletableDeferred()
        background.gate = CompletableDeferred()
        toReady()
        start()
        pass(4_000)
        repository.freeGate?.complete(Unit)
        settle()
        pass(4_000)
        assertEquals(Phase.Starting, phase)
        background.gate?.complete(Unit)
        settle()
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun leavingAfterTheRecorderStarted() = sessionTest {
        toStarting()
        leaveApp()
        assertEquals(Phase.Starting, phase)
        emit(Started(DRAFT, RecordedSound.On))
        assertEquals(recording(0), phase)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))

        background.isAvailable = false
        returnToApp()
        emit(CameraReady(zoomRange))
        start()
        leaveApp()
        assertEquals(Phase.Stopping(StopReason.Background, 0), phase)
        emit(Finished("draft2", FinishCause.Requested))
        assertEquals(Phase.CameraOff, phase)
        assertEquals(2, background.releaseCount)
    }

    @Test
    fun permitIsNotRequestedWhenStorageRefuses() = sessionTest {
        repository.free = 0
        toReady()
        start()
        assertEquals(0, background.acquiredWithAudio.size)
        assertEquals(0, background.releaseCount)
    }

    @Test
    fun visibilityAloneChangesNothingWithoutARecording() = sessionTest {
        toReady()
        appVisible(false)
        appVisible(true)
        assertEquals(Phase.Ready, phase)
    }

    // Quality

    @Test
    fun cameraOpensWithTheChosenQuality() = sessionTest {
        choose(VideoQuality.SpaceSaver)
        assertEquals(0, recorder.openCount)
        toReady()
        assertEquals(listOf(VideoQuality.SpaceSaver), recorder.openedConfigs.map { it.quality })
    }

    @Test
    fun qualityChangedWhileReadyOrOpeningReopensTheCamera() = sessionTest {
        toReady()
        choose(VideoQuality.Standard)
        assertEquals(Phase.Opening, phase)
        assertEquals(1, recorder.closeCount)
        choose(VideoQuality.SpaceSaver)
        assertEquals(2, recorder.openCount)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Opening, phase)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(
            listOf(VideoQuality.High, VideoQuality.Standard, VideoQuality.SpaceSaver),
            recorder.openedConfigs.map { it.quality },
        )
    }

    @Test
    fun qualityChangedWhileRecordingAppliesOnceAfterwards() = sessionTest {
        toRecording()
        choose(VideoQuality.Standard)
        choose(VideoQuality.SpaceSaver)
        assertEquals(recording(0), phase)
        assertEquals(1, recorder.openCount)
        stop()
        assertEquals(1, recorder.openCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Opening, phase)
        assertEquals(Notice.Saved(StopReason.User), notice)
        assertEquals(listOf(VideoQuality.High, VideoQuality.SpaceSaver), recorder.openedConfigs.map { it.quality })
        assertEquals("release", calls.last())
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(2, recorder.openCount)
    }

    @Test
    fun qualityChangedBackWhileRecordingDoesNotReopen() = sessionTest {
        toRecording()
        choose(VideoQuality.Standard)
        choose(VideoQuality.High)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Ready, phase)
        assertEquals(1, recorder.openCount)
    }

    // Zoom

    @Test
    fun ratioChangesTheRunningCameraWithoutReopening() = sessionTest {
        toReady()
        zoom(Zoom.Ratio(2f))
        assertEquals(Zoom.Ratio(2f), zoom)
        assertEquals(Phase.Ready, phase)

        start()
        emit(Started(DRAFT, RecordedSound.On))
        progress(3_000)
        zoom(Zoom.Ratio(5f))
        assertEquals(Zoom.Ratio(5f), zoom)
        assertEquals(recording(3_000), phase)
        assertEquals(listOf(2f, 5f), recorder.zoomRatios)

        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Ready, phase)
        assertEquals(Zoom.Ratio(5f), zoom)
        assertEquals(1, recorder.openCount)
        assertEquals(0, recorder.closeCount)
    }

    @Test
    fun ratioStaysWithinTheRange() = sessionTest {
        toReady()
        zoom(Zoom.Ratio(50f))
        assertEquals(Zoom.Ratio(10f), zoom)
        zoom(Zoom.Ratio(0.2f))
        assertEquals(Zoom.Ratio(1f), zoom)
        assertEquals(listOf(10f, 1f), recorder.zoomRatios)
    }

    @Test
    fun zoomIsLimitedToTenEvenIfTheCameraOffersMore() = sessionTest {
        wanted(true)
        emit(CameraReady(ZoomCapabilities(min = 0.6f, max = 30f, hasWideLens = false)))
        zoom(Zoom.Ratio(30f))
        zoom(Zoom.Ratio(0.1f))
        assertEquals(listOf(10f, 0.6f), recorder.zoomRatios)
    }

    @Test
    fun zoomIsUsedWheneverTheCameraOpens() {
        settings.value = AppSettings(zoom = Zoom.Ratio(3f))
        sessionTest {
            toReady()
            assertEquals(Zoom.Ratio(3f), zoom)
            zoom(Zoom.Ratio(2f))
            wanted(false)
            assertNull(zoom)
            toReady()
            assertEquals(Zoom.Ratio(2f), zoom)
            assertEquals(listOf<Zoom>(Zoom.Ratio(3f), Zoom.Ratio(2f)), recorder.openedConfigs.map { it.zoom })
        }
    }

    @Test
    fun savedZoomOutsideTheRangeIsClamped() {
        settings.value = AppSettings(zoom = Zoom.Ratio(5f))
        sessionTest {
            wanted(true)
            emit(CameraReady(ZoomCapabilities(min = 1f, max = 2f, hasWideLens = false)))
            assertEquals(Phase.Ready, phase)
            assertEquals(Zoom.Ratio(2f), zoom)
        }
    }

    @Test
    fun anotherPictureRateReopensTheCameraButNeverDuringARecording() = sessionTest {
        toReady()
        settings.value = settings.value.copy(pictureRate = PictureRate.Low)
        settle()
        assertEquals(listOf(PictureRate.Normal, PictureRate.Low), recorder.openedConfigs.map { it.pictureRate })
        emit(CameraReady(zoomRange))
        start()
        emit(Started(DRAFT, RecordedSound.On))
        settings.value = settings.value.copy(pictureRate = PictureRate.Normal)
        settle()
        progress(1_000)
        assertEquals(2, recorder.openCount)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(PictureRate.Normal, recorder.openedConfigs.last().pictureRate)
        assertEquals(3, recorder.openCount)
    }

    @Test
    fun savingTheZoomCausesNoSecondChange() = sessionTest {
        toReady()
        zoom(Zoom.Ratio(2f))
        settings.value = settings.value.copy(zoom = Zoom.Ratio(2f))
        settle()
        zoom(Zoom.Ratio(2f))
        assertEquals(listOf(2f), recorder.zoomRatios)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun qualityChangeKeepsTheZoom() = sessionTest {
        toReady()
        zoom(Zoom.Ratio(2f))
        choose(VideoQuality.Standard)
        assertEquals(CameraConfig(VideoQuality.Standard, Zoom.Ratio(2f)), recorder.openedConfigs.last())
        emit(CameraReady(zoomRange))
        assertEquals(Zoom.Ratio(2f), zoom)
        assertEquals(2, recorder.openCount)
    }

    @Test
    fun zoomIsIgnoredWithoutARunningCamera() = sessionTest {
        zoom(Zoom.Ratio(2f))
        wanted(true)
        assertEquals(Phase.Opening, phase)
        zoom(Zoom.Ratio(3f))
        zoom(Zoom.WideLens)
        emit(CameraFailed(CameraProblem.InUse))
        zoom(Zoom.Ratio(5f))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
        assertNull(zoom)
        assertEquals(emptyList(), recorder.zoomRatios)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun lensChangeReopensTheCameraOnce() = sessionTest {
        toReady()
        zoom(Zoom.WideLens)
        assertEquals(Phase.Opening, phase)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(Zoom.WideLens, zoom)
        assertEquals(2, recorder.openCount)

        zoom(Zoom.WideLens)
        assertEquals(2, recorder.openCount)

        zoom(Zoom.Ratio(3f))
        emit(CameraReady(zoomRange))
        assertEquals(Zoom.Ratio(3f), zoom)
        assertEquals(
            listOf(Zoom.Ratio(1f), Zoom.WideLens, Zoom.Ratio(3f)),
            recorder.openedConfigs.map { it.zoom },
        )
        assertEquals(emptyList(), recorder.zoomRatios)
    }

    @Test
    fun lensCannotChangeDuringARecording() = sessionTest {
        toRecording()
        zoom(Zoom.WideLens)
        assertEquals(recording(0), phase)
        stop()
        zoom(Zoom.WideLens)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Ready, phase)
        assertEquals(Zoom.Ratio(1f), zoom)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun unusableWideLensFallsBackWithoutReopening() {
        settings.value = AppSettings(zoom = Zoom.WideLens)
        sessionTest {
            wanted(true)
            emit(CameraReady(zoomRange.copy(hasWideLens = false)))
            assertEquals(Phase.Ready, phase)
            assertEquals(Zoom.Ratio(1f), zoom)
            zoom(Zoom.WideLens)
            assertEquals(Phase.Ready, phase)
            assertEquals(1, recorder.openCount)
        }
    }

    // Both cameras

    private fun Harness.use(mode: CameraMode, layout: DualLayout = DualLayout.Inset) {
        settings.value = settings.value.copy(cameraMode = mode, dualLayout = layout)
        settle()
    }

    private val openedLayouts get() = recorder.openedConfigs.map { it.dualLayout }

    @Test
    fun onlyTheRearCameraOpensByDefault() = sessionTest {
        toReady()
        assertEquals(listOf<DualLayout?>(null), openedLayouts)
    }

    @Test
    fun modeAndLayoutReopenTheCameraWhenReady() = sessionTest {
        toReady()
        use(CameraMode.FrontAndRear)
        assertEquals(Phase.Opening, phase)
        emit(CameraReady(zoomRange))
        use(CameraMode.FrontAndRear, DualLayout.Split)
        emit(CameraReady(zoomRange))
        use(CameraMode.RearOnly, DualLayout.Split)
        emit(CameraReady(zoomRange))
        assertEquals(listOf(null, DualLayout.Inset, DualLayout.Split, null), openedLayouts)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun layoutDoesNotMatterForOneCamera() = sessionTest {
        toReady()
        use(CameraMode.RearOnly, DualLayout.Split)
        assertEquals(Phase.Ready, phase)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun modeChangedWhileRecordingAppliesAfterwards() = sessionTest {
        toRecording()
        use(CameraMode.FrontAndRear)
        assertEquals(recording(0), phase)
        assertEquals(1, recorder.openCount)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Opening, phase)
        assertEquals(listOf(null, DualLayout.Inset), openedLayouts)
    }

    @Test
    fun ratioWithBothCamerasDoesNotReopen() = sessionTest {
        use(CameraMode.FrontAndRear)
        toReady()
        zoom(Zoom.Ratio(2f))
        assertEquals(listOf(2f), recorder.zoomRatios)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun wideLensReturnsWithTheRearCameraOnly() {
        settings.value = AppSettings(zoom = Zoom.WideLens)
        sessionTest {
            toReady()
            use(CameraMode.FrontAndRear)
            emit(CameraReady(zoomRange.copy(hasWideLens = false)))
            assertEquals(Zoom.Ratio(1f), zoom)
            assertEquals(Phase.Ready, phase)
            use(CameraMode.RearOnly)
            emit(CameraReady(zoomRange))
            assertEquals(Zoom.WideLens, zoom)
            assertEquals(List(3) { Zoom.WideLens }, recorder.openedConfigs.map { it.zoom })
        }
    }

    @Test
    fun ratioChosenWithBothCamerasReplacesTheWideLens() {
        settings.value = AppSettings(zoom = Zoom.WideLens, cameraMode = CameraMode.FrontAndRear)
        sessionTest {
            wanted(true)
            emit(CameraReady(zoomRange.copy(hasWideLens = false)))
            zoom(Zoom.Ratio(1f))
            use(CameraMode.RearOnly)
            emit(CameraReady(zoomRange))
            assertEquals(Zoom.Ratio(1f), zoom)
        }
    }

    @Test
    fun rebindThatNeverBecomesReadyShowsTheFailure() = sessionTest {
        use(CameraMode.FrontAndRear)
        toReady()
        emit(CameraFailed(CameraProblem.Timeout))
        assertEquals(Phase.Failed(CameraProblem.Timeout), phase)
    }

    @Test
    fun frontCameraFailureEndsAndKeepsTheRecording() = sessionTest {
        use(CameraMode.FrontAndRear)
        toRecording()
        emit(CameraFailed(CameraProblem.FrontCamera))
        assertEquals(Phase.Stopping(StopReason.CameraLost, 0), phase)
        emit(Finished(DRAFT, FinishCause.SourceLost))
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(Notice.Saved(StopReason.CameraLost), notice)
        assertEquals(Phase.Failed(CameraProblem.FrontCamera), phase)

        use(CameraMode.RearOnly)
        session.retry()
        settle()
        assertEquals(listOf(DualLayout.Inset, null), openedLayouts)
    }

    @Test
    fun frontCameraFailureBeforeARecording() = sessionTest {
        use(CameraMode.FrontAndRear)
        toReady()
        emit(CameraFailed(CameraProblem.FrontCamera))
        assertEquals(Phase.Failed(CameraProblem.FrontCamera), phase)
        session.retry()
        emit(CameraReady(zoomRange))
        start()
        emit(CameraFailed(CameraProblem.FrontCamera))
        emit(Finished(DRAFT, FinishCause.NoData))
        assertEquals(Phase.Failed(CameraProblem.FrontCamera), phase)
    }

    // Recording

    @Test
    fun checksStorageEveryFiveSecondsOfRecording() = sessionTest {
        toRecording()
        assertEquals(1, repository.freeCheckCount)
        progress(4_999)
        assertEquals(1, repository.freeCheckCount)
        progress(5_000)
        progress(9_999)
        assertEquals(2, repository.freeCheckCount)
        progress(10_000)
        assertEquals(3, repository.freeCheckCount)
        assertIs<Phase.Recording>(phase)
    }

    @Test
    fun lowStorageStopsRecording() = sessionTest {
        toRecording()
        repository.free = 199
        progress(5_000)
        assertEquals(Phase.Stopping(StopReason.LowStorage, 5_000), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.LowStorage), notice)
        assertEquals(Phase.Ready, phase)
    }

    // Sound

    @Test
    fun soundTurnedOffBeforeAsksForNoMicrophone() = sessionTest {
        wantSound(false)
        toReady()
        start()
        emit(Started(DRAFT, RecordedSound.NoTrack))
        assertEquals(listOf(false), background.acquiredWithAudio)
        assertEquals(listOf(DRAFT to false), recorder.started)
        assertEquals(recording(0, Sound.Off), phase)

        // It cannot be added, and the user does not have to think that it was.
        wantSound(true)
        progress(1_000, RecordedSound.NoTrack)
        assertEquals(recording(1_000, Sound.Off), phase)
    }

    @Test
    fun soundCanBeTurnedOffAndOnWhileRecording() = sessionTest {
        toRecording()
        wantSound(false)
        assertEquals(listOf(true), recorder.muteCalls)
        // Until the recorder says so, there still is sound.
        progress(1_000)
        assertEquals(recording(1_000), phase)
        progress(1_200, RecordedSound.Muted)
        assertEquals(recording(1_200, Sound.Muted), phase)
        wantSound(true)
        assertEquals(listOf(true, false), recorder.muteCalls)
        progress(1_400)
        assertEquals(recording(1_400), phase)
        assertEquals(1, recorder.openCount)
        assertEquals(0, recorder.stopCount)
    }

    @Test
    fun soundTurnedOffWhileStartingIsNotRecorded() = sessionTest {
        background.gate = CompletableDeferred()
        toStarting()
        wantSound(false)
        background.gate?.complete(Unit)
        settle()
        assertEquals(listOf(DRAFT to false), recorder.started)

        // Between the start and its first frame.
        wantSound(true)
        wantSound(false)
        assertEquals(listOf(false, true), recorder.muteCalls)
    }

    @Test
    fun soundTurnedOnWhileStartingWaitsForTheNextRecording() = sessionTest {
        wantSound(false)
        background.gate = CompletableDeferred()
        toStarting()
        wantSound(true)
        background.gate?.complete(Unit)
        settle()
        // The microphone was not asked for, so using it could fail.
        assertEquals(listOf(DRAFT to false), recorder.started)
        emit(Started(DRAFT, RecordedSound.NoTrack))
        assertEquals(recording(0, Sound.Off), phase)
    }

    @Test
    fun soundOnlyReachesARunningRecording() = sessionTest {
        toReady()
        wantSound(false)
        wantSound(true)
        assertEquals(1, recorder.openCount)
        toStopping()
        wantSound(false)
        emit(Finished(DRAFT, FinishCause.Requested))
        wantSound(true)
        assertEquals(listOf(true), recorder.muteCalls)
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    @Test
    fun whatTheUserHasToKnowAboutSound() {
        fun sound(recorded: RecordedSound, was: Boolean, wants: Boolean) = soundOf(recorded, was, wants)
        for (was in listOf(true, false)) for (wants in listOf(true, false)) {
            assertEquals(Sound.On, sound(RecordedSound.On, was, wants))
            assertEquals(Sound.Muted, sound(RecordedSound.Muted, was, wants))
        }
        assertEquals(Sound.Unavailable, sound(RecordedSound.NoTrack, was = true, wants = true))
        assertEquals(Sound.Off, sound(RecordedSound.NoTrack, was = true, wants = false))
        assertEquals(Sound.Off, sound(RecordedSound.NoTrack, was = false, wants = true))
        assertEquals(Sound.Unavailable, sound(RecordedSound.Failed, was = true, wants = true))
        // Whoever has turned sound off needs no warning.
        assertEquals(Sound.Muted, sound(RecordedSound.Failed, was = true, wants = false))
    }

    // Making room

    private fun clip(id: String, daysAgo: Int, sizeBytes: Long = 100, isKept: Boolean = false) =
        recording(id, (now - daysAgo.days).toEpochMilliseconds())
            .copy(sizeBytes = sizeBytes, isKept = isKept, tripId = -daysAgo.toLong())

    @Test
    fun oldestVideosMakeRoomToStart() = sessionTest {
        repository.recordings.value = listOf(clip("new", 1), clip("old", 2), clip("older", 3))
        repository.free = 450
        toRecording()
        assertEquals(listOf("older", "old"), repository.deleted)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.User, SpaceReport(deletedClips = 2)), notice)
    }

    @Test
    fun startWithEnoughSpaceDeletesNothing() = sessionTest {
        repository.recordings.value = listOf(clip("old", 2))
        repository.free = 500
        toRecording()
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun startDeletesNothingIfItWouldNotHelp() = sessionTest {
        repository.recordings.value = listOf(clip("one", 1, sizeBytes = 25), clip("two", 2, sizeBytes = 24))
        repository.free = 450
        toReady()
        start()
        assertEquals(Notice.StorageLowCannotStart(SpaceReport(obstacle = SpaceObstacle.TooLittleToGain)), notice)
        assertEquals(emptyList(), repository.deleted)
        assertEquals(0, recorder.started.size)
    }

    @Test
    fun startDeletesIfItJustHelps() = sessionTest {
        repository.recordings.value = listOf(clip("one", 1, sizeBytes = 25), clip("two", 2, sizeBytes = 25))
        repository.free = 450
        toRecording()
        assertEquals(listOf("two", "one"), repository.deleted)
    }

    @Test
    fun startThatStillFailsSaysWhatWasDeleted() = sessionTest {
        repository.recordings.value = listOf(clip("new", 1), clip("old", 2))
        repository.free = 450
        repository.deletingFreesSpace = false
        toReady()
        start()
        assertEquals(Notice.StorageLowCannotStart(SpaceReport(deletedClips = 2)), notice)
        assertEquals(0, recorder.started.size)
    }

    @Test
    fun littleGainWhileRecordingIsNotWorthTheVideos() = sessionTest {
        repository.recordings.value = listOf(clip("one", 1, sizeBytes = 100), clip("two", 2, sizeBytes = 25))
        toRecording()
        repository.free = 399
        progress(5_000)
        assertEquals(emptyList(), repository.deleted)
        assertEquals(recording(5_000), phase)

        // What is selected now only applies to the next recording.
        choose(VideoQuality.SpaceSaver)
        progress(10_000)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun theSameVideosAreWorthMoreTimeInALowerQuality() = sessionTest {
        repository.recordings.value = listOf(clip("one", 1, sizeBytes = 100), clip("two", 2, sizeBytes = 25))
        choose(VideoQuality.SpaceSaver)
        toRecording()
        choose(VideoQuality.High)
        repository.free = 399
        progress(5_000)
        assertEquals(listOf("two", "one"), repository.deleted)
    }

    @Test
    fun oneClipOfThreeMinutesWithoutSoundIsWorthDeleting() = sessionTest(RecordingLimits()) {
        val silentClipBytes = VideoQuality.High.videoBitsPerSecond / 8L * 180
        repository.recordings.value = listOf(clip("old", 2, sizeBytes = silentClipBytes))
        repository.free = 500_000_000
        toRecording()
        repository.free = 399_999_999
        progress(5_000)
        assertEquals(listOf("old"), repository.deleted)
    }

    @Test
    fun startStopsDeletingWhenAFailureMakesItUseless() = sessionTest {
        repository.recordings.value = listOf(clip("one", 1, sizeBytes = 25), clip("two", 2, sizeBytes = 25))
        repository.free = 450
        repository.undeletable += "two"
        toReady()
        start()
        assertEquals(emptyList(), repository.deleted)
        assertEquals(Notice.StorageLowCannotStart(SpaceReport(obstacle = SpaceObstacle.TooLittleToGain)), notice)
    }

    @Test
    fun recordingStopsDeletingWhenAFailureMakesItUseless() = sessionTest {
        repository.recordings.value = listOf(clip("one", 1), clip("two", 2))
        repository.undeletable += "two"
        toRecording()
        repository.free = 399
        progress(5_000)
        assertEquals(emptyList(), repository.deleted)
        assertEquals(recording(5_000), phase)
    }

    @Test
    fun recordingEndsWithoutDeletingWhatWouldNotHelp() = sessionTest {
        repository.recordings.value = listOf(clip("one", 1))
        toRecording()
        repository.free = 199
        progress(5_000)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.LowStorage), notice)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun startSaysWhenOnlyKeptVideosAreLeft() = sessionTest {
        repository.recordings.value = listOf(clip("kept", 1, isKept = true))
        repository.free = 450
        toReady()
        start()
        assertEquals(Notice.StorageLowCannotStart(SpaceReport(obstacle = SpaceObstacle.OnlyKeptLeft)), notice)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun cancellingAStartEndsMakingRoom() = sessionTest {
        repository.recordings.value = listOf(clip("new", 1), clip("old", 2), clip("older", 3))
        repository.free = 300
        repository.deleteGate = CompletableDeferred()
        toReady()
        start()
        pass(60_000)
        assertEquals(Phase.Starting, phase)
        stop()
        repository.deleteGate?.complete(Unit)
        settle()
        assertEquals(listOf("older"), repository.deleted)
        assertEquals(Notice.StartCancelled(SpaceReport(deletedClips = 1)), notice)
        assertEquals(Phase.Ready, phase)
        assertEquals(0, recorder.started.size)
    }

    @Test
    fun cancellingAStartWithoutDeletionsSaysNothing() = sessionTest {
        repository.recordings.value = listOf(clip("old", 2))
        repository.free = 450
        repository.freeGate = CompletableDeferred()
        toReady()
        start()
        stop()
        repository.freeGate?.complete(Unit)
        settle()
        assertNull(notice)
        assertEquals(emptyList(), repository.deleted)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun stoppingWhileRoomIsMadeCountsTheLastVideo() = sessionTest {
        repository.recordings.value = listOf(clip("old", 2), clip("older", 3))
        toRecording()
        repository.free = 399
        repository.deleteGate = CompletableDeferred()
        progress(5_000)
        stop()
        // The recorder may take its time to finish the file.
        repository.deleteGate?.complete(Unit)
        settle()
        assertEquals(listOf("older"), repository.deleted)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(listOf("older"), repository.deleted)
        assertEquals(Notice.Saved(StopReason.User, SpaceReport(deletedClips = 1)), notice)
    }

    @Test
    fun aRecordingThatEndsByItselfCountsTheLastVideo() = sessionTest {
        repository.recordings.value = listOf(clip("old", 2), clip("older", 3))
        toRecording()
        repository.free = 399
        repository.deleteGate = CompletableDeferred()
        progress(5_000)
        emit(Finished(DRAFT, FinishCause.EncoderError))
        repository.deleteGate?.complete(Unit)
        settle()
        assertEquals(listOf("older"), repository.deleted)
        assertEquals(Notice.Saved(StopReason.Error, SpaceReport(deletedClips = 1)), notice)
    }

    @Test
    fun oldestVideosMakeRoomWhileRecording() = sessionTest {
        repository.recordings.value =
            listOf(clip("new", 1), clip("old", 2), clip("kept", 3, isKept = true), clip("older", 4))
        toRecording()
        repository.free = 400
        progress(5_000)
        assertEquals(emptyList(), repository.deleted)
        repository.free = 399
        progress(10_000)
        assertEquals(listOf("older", "old", "new"), repository.deleted)
        assertEquals(recording(10_000), phase)

        repository.free = 199
        progress(15_000)
        assertEquals(Phase.Stopping(StopReason.LowStorage, 15_000), phase)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.LowStorage, SpaceReport(3, obstacle = SpaceObstacle.OnlyKeptLeft)), notice)
    }

    @Test
    fun runningTripGoesLast() = sessionTest {
        toRecording()
        repository.recordings.value = listOf(clip("first", 9).copy(tripId = TRIP), clip("other", 1))
        repository.free = 399
        progress(5_000)
        assertEquals(listOf("other", "first"), repository.deleted)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        val space = SpaceReport(deletedClips = 2, includesThisTrip = true)
        assertEquals(Notice.Saved(StopReason.User, space), notice)
    }

    @Test
    fun nothingIsDeletedIfTheUserWantsToStop() {
        settings.value = settings.value.copy(whenFull = WhenFull.StopRecording)
        stopsWhenFullWithoutDeleting()
    }

    @Test
    fun nothingIsDeletedUntilTheUserWasTold() {
        cleanupStore.spaceNews = SpaceNews.Unanswered
        stopsWhenFullWithoutDeleting()
    }

    private fun stopsWhenFullWithoutDeleting() = sessionTest {
        repository.recordings.value = listOf(clip("old", 2))
        repository.free = 550
        toRecording()
        repository.free = 250
        progress(5_000)
        assertEquals(recording(5_000), phase)
        repository.free = 199
        progress(10_000)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.LowStorage), notice)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun oneStorageCheckAtATime() = sessionTest {
        toRecording()
        repository.recordings.value = listOf(clip("old", 2), clip("older", 3))
        repository.free = 350
        repository.deleteGate = CompletableDeferred()
        progress(5_000)
        progress(12_000)
        progress(19_000)
        assertEquals(listOf("older"), repository.deleted)
        repository.deleteGate?.complete(Unit)
        settle()
        val checks = repository.freeCheckCount
        progress(23_999)
        assertEquals(checks, repository.freeCheckCount)
        progress(24_000)
        assertEquals(checks + 1, repository.freeCheckCount)
    }

    @Test
    fun lowStorageResultAfterStopIsIgnored() = sessionTest {
        toRecording()
        repository.freeGate = CompletableDeferred()
        repository.free = 0
        progress(5_000)
        stop()
        repository.freeGate?.complete(Unit)
        settle()
        assertEquals(Phase.Stopping(StopReason.User, 5_000), phase)
        assertEquals(1, recorder.stopCount)
    }

    @Test
    fun failingStorageCheckDoesNotStopRecording() = sessionTest {
        toRecording()
        repository.freeError = IllegalStateException("stat failed")
        progress(5_000)
        assertEquals(recording(5_000), phase)
    }

    @Test
    fun cameraFailureWhileRecordingSavesAndCanBeRetried() = sessionTest {
        toRecording()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Stopping(StopReason.CameraLost, 0), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
        assertEquals(Notice.Saved(StopReason.CameraLost), notice)
        assertEquals(1, recorder.closeCount)
        session.retry()
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun progressStallCountsAsCameraLost() = sessionTest {
        toRecording()
        pass(4_000)
        progress(4_000)
        pass(4_999)
        assertEquals(recording(4_000), phase)
        pass(1)
        assertEquals(Phase.Stopping(StopReason.CameraLost, 4_000), phase)
        assertEquals(1, recorder.stopCount)
    }

    @Test
    fun unrequestedFinishIsSavedWithItsReason() {
        val expected = mapOf(
            FinishCause.StorageFull to StopReason.LowStorage,
            FinishCause.SourceLost to StopReason.CameraLost,
            FinishCause.EncoderError to StopReason.Error,
            FinishCause.NoData to StopReason.Error,
            FinishCause.Requested to StopReason.Error,
        )
        assertEquals(FinishCause.entries.toSet(), expected.keys + FinishCause.NothingAtLowRate)
        expected.forEach { (cause, reason) ->
            listOf(true, false).forEach { hadStarted ->
                val recorder = FakeVideoRecorder()
                val repository = FakeRecordingRepository()
                val background = FakeBackgroundCapture()
                runTest {
                    val session = RecordingSession(
                        recorder, repository, background, cleanup(backgroundScope), settings, backgroundScope, limits,
                    )
                    session.setCameraWanted(true)
                    recorder.emit(CameraReady(zoomRange))
                    runCurrent()
                    session.start(true)
                    if (hadStarted) recorder.emit(Started(DRAFT, RecordedSound.On))
                    runCurrent()
                    recorder.emit(Finished(DRAFT, cause))
                    runCurrent()
                    assertEquals(Notice.Saved(reason), session.state.value.notice, "$cause")
                    assertEquals(listOf(DRAFT), repository.committed)
                    val next =
                        if (reason == StopReason.CameraLost) Phase.Failed(CameraProblem.Unknown) else Phase.Ready
                    assertEquals(next, session.state.value.phase, "$cause")
                    assertEquals(1, background.releaseCount, "$cause")
                }
            }
        }
    }

    /** What the recorder says when it opens the camera in the usual way after a recording without a picture. */
    private fun Harness.nothingCame(draftId: String = DRAFT) {
        recorder.emit(CameraReopens)
        emit(Finished(draftId, FinishCause.NothingAtLowRate))
    }

    @Test
    fun aRecordingWithoutPicturesStartsAgainInTheSameTrip() = sessionTest {
        toRecording()
        leaveApp()
        pass(5_000)
        assertEquals(Phase.Stopping(StopReason.CameraLost, 0), phase)
        nothingCame()
        assertEquals(Phase.Starting, phase)
        assertNull(notice, "Not before it is true")
        pass(3_000)
        assertEquals(1, recorder.started.size)
        emit(CameraReady(zoomRange))
        assertEquals(listOf(DRAFT to true, SECOND to true), recorder.started)
        emit(Started(SECOND, RecordedSound.On))
        assertEquals(recording(0), phase)
        assertEquals(Notice.StartedAgain, notice)
        assertEquals(TRIP, session.state.value.currentTripId)
        assertEquals(0, background.releaseCount)
        assertEquals(1, background.acquiredWithAudio.size)

        emit(Progress(SECOND, 4_000, RecordedSound.On))
        assertEquals(recording(4_000), phase)
        stop()
        emit(Finished(SECOND, FinishCause.Requested))
        assertEquals(listOf(DRAFT, SECOND), repository.committed)
        assertEquals(Notice.Saved(StopReason.User), notice)
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, background.releaseCount)
    }

    /** Opening the navigation right after the start is how the app is used. */
    @Test
    fun leavingWhileItStartsAgainDoesNotEndIt() = sessionTest {
        toRecording()
        nothingCame()
        assertTrue(session.state.value.isStartingAgain)
        leaveApp()
        assertEquals(Phase.Starting, phase)
        emit(CameraReady(zoomRange))
        returnToApp()
        leaveApp()
        emit(Started(SECOND, RecordedSound.On))
        assertEquals(recording(0), phase)
        assertFalse(session.state.value.isStartingAgain)
        assertEquals(0, background.releaseCount)
    }

    @Test
    fun itTellsWhereTheRunningRecordingBegan() = sessionTest {
        fun start() = session.state.value.recordingStartMs
        assertNull(start())
        toRecording()
        assertEquals(TRIP, start())
        repository.nextStartMs = 5_600
        nothingCame()
        emit(CameraReady(zoomRange))
        emit(Started(SECOND, RecordedSound.On))
        assertEquals(TRIP to TRIP + 5_600, session.state.value.currentTripId to start())
        emit(Progress(SECOND, 90_000, RecordedSound.On))
        assertEquals(TRIP + 5_600, start())
        stop()
        emit(Finished(SECOND, FinishCause.Requested))
        assertNull(start())
    }

    /** So a moment that is saved meanwhile is where the user tapped, and not at the beginning of the trip. */
    @Test
    fun whileItStartsAgainItTellsWhereTheLastRecordingEnded() = sessionTest {
        toRecording()
        progress(90_000)
        nothingCame()
        assertEquals(Phase.Starting, phase)
        assertEquals(TRIP + 90_000, session.state.value.recordingStartMs)

        repository.nextStartMs = 93_000
        emit(CameraReady(zoomRange))
        assertEquals(TRIP + 93_000, session.state.value.recordingStartMs)
    }

    @Test
    fun theSameAfterTheRecordingWasStoppedForIt() = sessionTest {
        toRecording()
        progress(4_000)
        pass(5_000)
        assertEquals(Phase.Stopping(StopReason.CameraLost, 4_000), phase)
        nothingCame()
        assertEquals(TRIP + 4_000, session.state.value.recordingStartMs)
    }

    /** Its name says when it began, and opening the camera can take seconds. */
    @Test
    fun theClipAfterARestartIsNotNamedBeforeTheCameraIsReady() = sessionTest {
        toRecording()
        nothingCame()
        pass(3_000)
        assertEquals(1, repository.draftCount)
        emit(CameraReady(zoomRange))
        assertEquals(2, repository.draftCount)
        assertEquals(SECOND, recorder.started.last().first)
    }

    @Test
    fun turnedOffSoundStaysOffWhenItStartsAgainButCanBeTurnedOn() = sessionTest {
        toRecording()
        wantSound(false)
        nothingCame()
        emit(CameraReady(zoomRange))
        assertEquals(listOf(DRAFT to true, SECOND to true), recorder.started)
        assertEquals(listOf(false, true), recorder.startedMuted)
        emit(Started(SECOND, RecordedSound.Muted))
        emit(Progress(SECOND, 200, RecordedSound.Muted))
        assertEquals(recording(200, Sound.Muted), phase)

        wantSound(true)
        assertEquals(false, recorder.muteCalls.last())
        emit(Progress(SECOND, 400, RecordedSound.On))
        assertEquals(recording(400), phase)
    }

    @Test
    fun soundThatIsTurnedOnWhileItStartsAgainIsThereFromTheBeginning() = sessionTest {
        toRecording()
        wantSound(false)
        nothingCame()
        wantSound(true)
        emit(CameraReady(zoomRange))
        assertEquals(listOf(false, false), recorder.startedMuted)
    }

    @Test
    fun startingAgainUsesNoMicrophoneThatWasNotAllowedAtTheStart() = sessionTest {
        settings.value = settings.value.copy(recordSound = false)
        toRecording()
        assertEquals(listOf(false), background.acquiredWithAudio)
        settings.value = settings.value.copy(recordSound = true)
        settle()
        nothingCame()
        emit(CameraReady(zoomRange))
        assertEquals(listOf(DRAFT to false, SECOND to false), recorder.started)
    }

    @Test
    fun aRecordingThatEndsByItselfWithoutPicturesStartsAgainToo() = sessionTest {
        toRecording()
        emit(CameraFailed(CameraProblem.Unknown))
        nothingCame()
        emit(CameraReady(zoomRange))
        emit(Started(SECOND, RecordedSound.On))
        assertEquals(recording(0), phase)
        stop()
        emit(Finished(SECOND, FinishCause.Requested))
        assertEquals(Phase.Ready, phase, "The failure of the camera is over")
    }

    @Test
    fun itStartsAgainOnlyOnce() = sessionTest {
        repository.emptyClips += setOf(DRAFT, SECOND)
        toRecording()
        nothingCame()
        emit(CameraReady(zoomRange))
        emit(Started(SECOND, RecordedSound.On))
        nothingCame(SECOND)
        assertEquals(Notice.NotSaved(StopReason.CameraLost), notice)
        assertEquals(2, repository.draftCount)
        assertEquals(1, background.releaseCount)
        assertNull(session.state.value.currentTripId)
    }

    @Test
    fun itDoesNotStartAgainAgainstTheUser() = sessionTest {
        toRecording()
        stop()
        nothingCame()
        assertEquals(Notice.Saved(StopReason.User), notice)
        emit(CameraReady(zoomRange))

        start()
        emit(Started(SECOND, RecordedSound.On))
        pass(5_000)
        assertEquals(Phase.Stopping(StopReason.CameraLost, 0), phase)
        stop()
        nothingCame(SECOND)
        assertEquals(Notice.Saved(StopReason.CameraLost), notice)
        assertEquals(2, repository.draftCount)
    }

    @Test
    fun aStopWhileItStartsAgainSavesWhatThereIs() = sessionTest {
        toRecording()
        nothingCame()
        stop()
        assertEquals(Notice.Saved(StopReason.User), notice)
        assertFalse(session.state.value.isStartingAgain)
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(Phase.Opening, phase)
        assertEquals(1, background.releaseCount)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun withoutPermitItDoesNotStartAgainBehindAnotherApp() = sessionTest {
        background.isAvailable = false
        toStarting()
        emit(Started(DRAFT, RecordedSound.On))
        pass(5_000)
        leaveApp()
        nothingCame()
        assertEquals(Notice.Saved(StopReason.CameraLost), notice)
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, repository.draftCount)

        returnToApp()
        emit(CameraReady(zoomRange))
        start()
        nothingCame(SECOND)
        leaveApp()
        assertEquals(Notice.Saved(StopReason.Background), notice)
        assertEquals(1 + 1, recorder.started.size)
    }

    @Test
    fun ifTheCameraDoesNotComeBackTheUserIsTold() = sessionTest {
        toRecording()
        nothingCame()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Notice.Saved(StopReason.CameraLost), notice)
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)

        session.retry()
        emit(CameraReady(zoomRange))
        start()
        emit(Started(SECOND, RecordedSound.On))
        nothingCame(SECOND)
        pass(15_000)
        assertEquals(Notice.Saved(StopReason.CameraLost), notice)
        assertEquals(Phase.Failed(CameraProblem.Timeout), phase)
        assertEquals(2, background.releaseCount)
    }

    @Test
    fun ifStorageFailsItDoesNotStartAgain() = sessionTest {
        toRecording()
        repository.draftError = IllegalStateException("gone")
        nothingCame()
        emit(CameraReady(zoomRange))
        assertEquals(Notice.Saved(StopReason.Error), notice)
        assertEquals(1, background.releaseCount)
        assertEquals(Phase.Ready, phase)
    }

    private fun Harness.automatic(rate: Int?) {
        session.setAutomaticRate(rate)
        settle()
    }

    private val Harness.coolRate get() = session.state.value.coolRate
    private val normal = CameraConfig(VideoQuality.High, Zoom.Ratio(1f), dualLayout = null)
    private val cooled = normal.copy(pictureRate = PictureRate.Low, isRateAutomatic = true)

    @Test
    fun onAHotPhoneTheCameraOpensWithFewerPictures() = sessionTest {
        toReady()
        automatic(15)
        assertEquals(Phase.Opening, phase)
        assertEquals(listOf(normal, cooled), recorder.openedConfigs)
        assertEquals(CoolRate(15, isUsed = false), coolRate)
        emit(CameraReady(zoomRange, picturesPerSecond = 15))
        assertEquals(Phase.Ready, phase)
        assertEquals(CoolRate(15, isUsed = true), coolRate)

        automatic(null)
        assertEquals(normal, recorder.openedConfigs.last())
        assertNull(coolRate)
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(3, recorder.openCount)
    }

    @Test
    fun theHeatCanBeKnownWhileTheCameraStillOpens() = sessionTest {
        wanted(true)
        automatic(15)
        assertEquals(1, recorder.openCount)
        emit(CameraReady(zoomRange))
        assertEquals(listOf(normal, cooled), recorder.openedConfigs)
        emit(CameraReady(zoomRange, picturesPerSecond = 15))
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun aRecordingKeepsItsPicturesUntilItEnds() = sessionTest {
        toRecording()
        automatic(15)
        assertEquals(recording(0), phase)
        assertEquals(1, recorder.openCount)
        assertEquals(CoolRate(15, isUsed = false), coolRate)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(cooled, recorder.openedConfigs.last())
        emit(CameraReady(zoomRange, picturesPerSecond = 15))
        assertNotNull(notice, "What happened to the recording is still told")

        start()
        emit(Started(SECOND, RecordedSound.On))
        automatic(null)
        assertEquals(CoolRate(15, isUsed = true), coolRate, "Until the recording ends")
        assertEquals(2, recorder.openCount)
        stop()
        emit(Finished(SECOND, FinishCause.Requested))
        assertEquals(normal, recorder.openedConfigs.last())
        assertNull(coolRate)
    }

    @Test
    fun aCameraThatRefusesTheRateIsNotAskedAgainAtOnce() = sessionTest {
        toReady()
        automatic(15)
        // The recorder has opened it in the usual way instead.
        emit(CameraReady(zoomRange))
        assertEquals(Phase.Ready, phase)
        assertEquals(2, recorder.openCount)
        assertNull(coolRate)
        start()
        emit(Started(DRAFT, RecordedSound.On))
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Ready, phase)
        assertEquals(2, recorder.openCount)

        wanted(false)
        wanted(true)
        assertEquals(cooled, recorder.openedConfigs.last())
    }

    @Test
    fun theUsersOwnRateIsLeftAlone() = sessionTest {
        settings.value = settings.value.copy(pictureRate = PictureRate.Low)
        toReady()
        automatic(15)
        assertEquals(Phase.Ready, phase)
        assertEquals(listOf(normal.copy(pictureRate = PictureRate.Low)), recorder.openedConfigs)
    }

    @Test
    fun withoutPicturesTheTripGoesOnAsUsualAndSaysSo() = sessionTest {
        toReady()
        automatic(15)
        emit(CameraReady(zoomRange, picturesPerSecond = 15))
        start()
        emit(Started(DRAFT, RecordedSound.On))
        nothingCame()
        emit(CameraReady(zoomRange))
        emit(Started(SECOND, RecordedSound.On))
        assertEquals(recording(0), phase)
        assertEquals(Notice.StartedAgain, notice)
        assertNull(coolRate)
        stop()
        emit(Finished(SECOND, FinishCause.Requested))
        assertEquals(Phase.Ready, phase)
        assertEquals(2, recorder.openCount)
    }

    @Test
    fun soundLostAndRegainedWhileRecordingIsVisible() = sessionTest {
        toRecording()
        progress(1_000, RecordedSound.Failed)
        assertEquals(recording(1_000, Sound.Unavailable), phase)
        progress(2_000)
        assertEquals(recording(2_000), phase)
    }

    // Stopping

    @Test
    fun leavingWhileStoppingKeepsReasonTimeAndTimeout() {
        val stops = mapOf<StopReason, Harness.() -> Unit>(
            StopReason.User to { stop() },
            StopReason.LowStorage to {
                repository.free = 0
                progress(5_000)
            },
        )
        background.isAvailable = false
        stops.forEach { (reason, stopRecording) ->
            repository.free = Long.MAX_VALUE
            repository.draftCount = 0
            repository.committed.clear()
            recorder.stopCount = 0
            sessionTest {
                toStarting()
                emit(Started(DRAFT, RecordedSound.On))
                progress(4_000)
                stopRecording()
                val stopping = phase
                assertEquals(reason, assertIs<Phase.Stopping>(stopping).reason)
                pass(3_000)
                leaveApp()
                assertEquals(stopping, phase)
                assertEquals(1, recorder.stopCount)
                pass(7_000)
                assertEquals(Notice.Saved(reason), notice)
                assertEquals(listOf(DRAFT), repository.committed)
            }
        }
    }

    @Test
    fun repeatedStopIsHarmless() = sessionTest {
        toRecording()
        stop()
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(1, recorder.stopCount)
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun leavingWhileStoppingClosesCameraAfterSaving() = sessionTest {
        toStopping()
        wanted(false)
        assertEquals(Phase.Stopping(StopReason.User, 0), phase)
        assertEquals(0, recorder.closeCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, recorder.closeCount)
    }

    @Test
    fun returningWhileStoppingKeepsCameraOpen() = sessionTest {
        background.isAvailable = false
        toStarting()
        emit(Started(DRAFT, RecordedSound.On))
        leaveApp()
        returnToApp()
        assertEquals(Phase.Stopping(StopReason.Background, 0), phase)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Ready, phase)
        assertEquals(0, recorder.closeCount)
        assertEquals(1, recorder.openCount)
    }

    @Test
    fun leavingWhileCommittingIsRemembered() = sessionTest {
        repository.commitGate = CompletableDeferred()
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertIs<Phase.Stopping>(phase)
        wanted(false)
        assertIs<Phase.Stopping>(phase)
        repository.commitGate?.complete(Unit)
        settle()
        assertEquals(Phase.CameraOff, phase)
    }

    @Test
    fun cameraFailureWhileStoppingLeadsToFailedAfterSaving() = sessionTest {
        toStopping()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Stopping(StopReason.User, 0), phase)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
        assertEquals(1, recorder.closeCount)
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    @Test
    fun cameraFailureDuringCommitIsShownAfterSaving() = sessionTest {
        repository.commitGate = CompletableDeferred()
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Stopping(StopReason.User, 0), phase)
        repository.commitGate?.complete(Unit)
        settle()
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
        assertEquals(Notice.Saved(StopReason.User), notice)
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(1, background.releaseCount)
    }

    @Test
    fun specificCameraProblemWinsOverVagueOnes() = sessionTest {
        toRecording()
        emit(CameraFailed(CameraProblem.Unknown))
        emit(CameraFailed(CameraProblem.InUse))
        emit(CameraFailed(CameraProblem.Unknown))
        pass(10_000)
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
    }

    @Test
    fun stopTimeoutClosesCameraThenCommitsAnyway() = sessionTest {
        toStopping()
        pass(4_999)
        assertEquals(0, recorder.closeCount)
        pass(1)
        assertEquals(1, recorder.closeCount)
        assertEquals(emptyList(), repository.committed)
        pass(5_000)
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(Phase.Failed(CameraProblem.Timeout), phase)
        assertEquals(Notice.Saved(StopReason.User), notice)
        emit(Finished(DRAFT, FinishCause.SourceLost))
        assertEquals(listOf(DRAFT), repository.committed)
    }

    @Test
    fun stopTimeoutWhenNotWantedEndsWithCameraOff() = sessionTest {
        toStopping()
        leaveApp()
        pass(10_000)
        assertEquals(Phase.CameraOff, phase)
        assertEquals(listOf(DRAFT), repository.committed)
    }

    @Test
    fun finishAfterForcedCloseIsSavedOnce() = sessionTest {
        toStopping()
        pass(6_000)
        emit(Finished(DRAFT, FinishCause.SourceLost))
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(Phase.Failed(CameraProblem.Timeout), phase)
        pass(60_000)
        assertEquals(listOf(DRAFT), repository.committed)
    }

    @Test
    fun commitWithoutFootageIsReportedAsNotSaved() = sessionTest {
        repository.commitKeepsFile = false
        toStopping()
        emit(Finished(DRAFT, FinishCause.NoData))
        assertEquals(Notice.NotSaved(StopReason.User), notice)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun failedCommitIsReportedAsSavedLaterAndKeepsTheDraft() = sessionTest {
        repository.commitError = IllegalStateException("rename failed")
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.SavedLater(setOf(DRAFT), StopReason.User), notice)
        assertEquals(Phase.Ready, phase)
        assertEquals(emptyList(), repository.discarded)
        assertEquals(1, background.releaseCount)
    }

    @Test
    fun recoveredVideoIsReportedAsSaved() = sessionTest {
        repository.commitError = IllegalStateException("rename failed")
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        repository.lateCommits.value = mapOf(DRAFT to LateCommit.Waiting, "another" to LateCommit.Saved)
        settle()
        assertEquals(Notice.SavedLater(setOf(DRAFT), StopReason.User), notice)

        repository.lateCommits.value = mapOf(DRAFT to LateCommit.Saved)
        settle()
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    @Test
    fun videoRecoveredBeforeTheFailureIsReportedCountsAsSaved() = sessionTest {
        repository.commitError = IllegalStateException("rename failed")
        repository.lateCommits.value = mapOf(DRAFT to LateCommit.Saved)
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    @Test
    fun droppedDraftIsNoLongerCalledSafe() = sessionTest {
        repository.commitError = IllegalStateException("rename failed")
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        repository.lateCommits.value = mapOf(DRAFT to LateCommit.Dropped)
        settle()
        assertEquals(Notice.NotSaved(StopReason.User), notice)
    }

    @Test
    fun recoveryDoesNotBringBackADismissedNotice() = sessionTest {
        repository.commitError = IllegalStateException("rename failed")
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        session.dismissNotice()
        repository.lateCommits.value = mapOf(DRAFT to LateCommit.Saved)
        settle()
        assertNull(notice)
    }

    // Several clips

    private val second = RecordingDraft("clip2", TRIP)
    private val third = RecordingDraft("clip3", TRIP)

    private fun Harness.switchTo(next: RecordingDraft, from: RecordingDraft) {
        emit(ClipStarted(DRAFT, next))
        emit(ClipFinished(DRAFT, from))
    }

    @Test
    fun clipLengthOfTheSettingIsUsedFromTheNextRecording() = sessionTest {
        toRecording()
        settings.value = settings.value.copy(clipLength = ClipLength.DoNotSplit)
        assertFalse(session.state.value.isOneFile, "Only the next one")
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        start()
        assertEquals(listOf(3.minutes, null), recorder.clipLengths)
        assertTrue(session.state.value.isOneFile)
    }

    @Test
    fun finishedClipIsSavedWhileRecordingGoesOn() = sessionTest {
        toRecording()
        progress(20_000)
        emit(ClipStarted(DRAFT, second))
        assertEquals(emptyList(), repository.committed)
        emit(ClipFinished(DRAFT, RecordingDraft(DRAFT, TRIP)))
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(recording(20_000), phase)
        assertEquals(0, recorder.stopCount)
        assertEquals(0, background.releaseCount)

        progress(20_200)
        assertEquals(recording(20_200), phase)
        switchTo(third, from = second)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(listOf(DRAFT, second.id, third.id), repository.committed)
        assertEquals(Notice.Saved(StopReason.User), notice)
        assertEquals(Phase.Ready, phase)
        assertEquals(emptyList(), repository.discarded)
    }

    @Test
    fun currentTripIsKnownFromTheStartUntilEverythingIsSaved() = sessionTest {
        toReady()
        assertNull(session.state.value.currentTripId)
        start()
        assertEquals(TRIP, session.state.value.currentTripId)
        emit(Started(DRAFT, RecordedSound.On))
        stop()
        assertEquals(TRIP, session.state.value.currentTripId)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertNull(session.state.value.currentTripId)
    }

    @Test
    fun oldVideosAreDeletedAfterAFinishedClip() = sessionTest {
        settings.value = settings.value.copy(deleteAfter = RetentionPeriod(1, RetentionUnit.Weeks))
        cleanupStore.lastAgeCheck = now
        repository.recordings.value = listOf(recording("old", (now - 8.days).toEpochMilliseconds()))
        toRecording()
        progress(1_000)
        assertEquals(emptyList(), repository.deleted)
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        assertEquals(listOf("old"), repository.deleted)
        assertEquals(recording(1_000), phase)
    }

    @Test
    fun aSlowCleanUpDoesNotDelayTheEnd() = sessionTest {
        settings.value = settings.value.copy(deleteAfter = RetentionPeriod(1, RetentionUnit.Weeks))
        cleanupStore.lastAgeCheck = now
        repository.recordings.value = listOf(recording("old", (now - 8.days).toEpochMilliseconds()))
        repository.deleteGate = CompletableDeferred()
        toRecording()
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.User), notice)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun switchingClipsDoesNotFeedTheStallTimeout() = sessionTest {
        toRecording()
        progress(1_000)
        pass(4_000)
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        pass(1_000)
        assertEquals(Phase.Stopping(StopReason.CameraLost, 1_000), phase)
    }

    @Test
    fun stopBetweenTheTwoClipEventsSavesBoth() = sessionTest {
        toRecording()
        emit(ClipStarted(DRAFT, second))
        stop()
        emit(ClipFinished(DRAFT, RecordingDraft(DRAFT, TRIP)))
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(listOf(DRAFT, second.id), repository.committed)
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    @Test
    fun clipStartedWhileStoppingIsSaved() = sessionTest {
        toStopping()
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(listOf(DRAFT, second.id), repository.committed)
    }

    @Test
    fun forcedEndingSavesBothOpenClipsInOrderAndIgnoresLateEvents() = sessionTest {
        toRecording()
        emit(ClipStarted(DRAFT, second))
        stop()
        pass(10_000)
        assertEquals(listOf(DRAFT, second.id), repository.committed)
        assertEquals(Notice.Saved(StopReason.User), notice)

        emit(ClipFinished(DRAFT, RecordingDraft(DRAFT, TRIP)))
        emit(ClipStarted(DRAFT, third))
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(listOf(DRAFT, second.id), repository.committed)
    }

    @Test
    fun eventsForUnknownClipsAreIgnored() = sessionTest {
        toRecording()
        emit(ClipFinished(DRAFT, third))
        emit(ClipStarted("old", second))
        emit(ClipFinished("old", RecordingDraft(DRAFT, TRIP)))
        assertEquals(emptyList(), repository.committed)
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        emit(ClipFinished(DRAFT, RecordingDraft(DRAFT, TRIP)))
        assertEquals(listOf(DRAFT), repository.committed)
    }

    @Test
    fun endWaitsForAClipThatIsStillBeingSaved() = sessionTest {
        toRecording()
        val gate = CompletableDeferred<Unit>()
        repository.commitGate = gate
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(listOf(DRAFT), repository.committed)
        assertEquals(0, background.releaseCount)
        gate.complete(Unit)
        settle()
        assertEquals(listOf(DRAFT, second.id), repository.committed)
        assertEquals(Notice.Saved(StopReason.User), notice)
        assertEquals(1, background.releaseCount)
    }

    @Test
    fun emptyLastClipDoesNotHideTheSavedOnes() = sessionTest {
        repository.emptyClips += second.id
        toRecording()
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    @Test
    fun nothingIsSavedIfEveryClipIsEmpty() = sessionTest {
        repository.commitKeepsFile = false
        toRecording()
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.NotSaved(StopReason.User), notice)
    }

    @Test
    fun clipThatCannotBeSavedIsTriedAgainWithTheNext() = sessionTest {
        repository.failingClips += DRAFT
        toRecording()
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        assertEquals(recording(0), phase)
        assertEquals(0, repository.recoveryCount)

        repository.onRecover = { repository.lateCommits.value = mapOf(DRAFT to LateCommit.Saved) }
        switchTo(third, from = second)
        assertEquals(1, repository.recoveryCount)
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    @Test
    fun savedLaterEndsOnceNoClipWaits() = sessionTest {
        repository.failingClips += setOf(DRAFT, second.id)
        toRecording()
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        val waiting = Notice.SavedLater(setOf(DRAFT, second.id), StopReason.User)
        assertEquals(waiting, notice)

        repository.lateCommits.value = mapOf(DRAFT to LateCommit.Dropped, second.id to LateCommit.Waiting)
        settle()
        assertEquals(waiting, notice)
        repository.lateCommits.value = mapOf(DRAFT to LateCommit.Dropped, second.id to LateCommit.Saved)
        settle()
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    @Test
    fun droppedClipDoesNotHideTheSavedOnes() = sessionTest {
        repository.failingClips += second.id
        toRecording()
        switchTo(second, from = RecordingDraft(DRAFT, TRIP))
        stop()
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.SavedLater(setOf(second.id), StopReason.User, isPartlySaved = true), notice)
        repository.lateCommits.value = mapOf(second.id to LateCommit.Dropped)
        settle()
        assertEquals(Notice.Saved(StopReason.User), notice)
    }

    // Everything else is ignored

    @Test
    fun eventsForAnotherDraftAreIgnored() = sessionTest {
        toStarting()
        emit(Started("old", RecordedSound.On))
        assertEquals(Phase.Starting, phase)
        emit(Started(DRAFT, RecordedSound.On))
        emit(Progress("old", 9_000, RecordedSound.On))
        emit(Finished("old", FinishCause.EncoderError))
        assertEquals(recording(0), phase)
        stop()
        emit(Finished("old", FinishCause.Requested))
        assertEquals(Phase.Stopping(StopReason.User, 0), phase)
        assertEquals(emptyList(), repository.committed)
    }

    @Test
    fun inputsThatDoNotApplyAreIgnored() = sessionTest {
        session.stop()
        session.retry()
        wanted(false)
        emit(CameraReady(zoomRange))
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(SessionState(), session.state.value)
        assertEquals(0, recorder.openCount)

        toReady()
        stop()
        session.retry()
        wanted(true)
        assertEquals(Phase.Ready, phase)
        assertEquals(1, recorder.openCount)

        start()
        emit(Started(DRAFT, RecordedSound.On))
        emit(CameraReady(zoomRange))
        emit(Started(DRAFT, RecordedSound.NoTrack))
        session.retry()
        assertEquals(recording(0), phase)
    }

    @Test
    fun noticeCanBeDismissed() = sessionTest {
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        session.dismissNotice()
        assertNull(notice)
        assertEquals(Phase.Ready, phase)
    }

    private fun recording(elapsedMs: Long, sound: Sound = Sound.On, continuesInBackground: Boolean = true) =
        Phase.Recording(elapsedMs, sound, continuesInBackground)

    private companion object {
        const val DRAFT = "draft1"
        const val SECOND = "draft2"
    }
}
