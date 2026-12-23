package dev.dashcam.poc.domain

import dev.dashcam.poc.domain.RecorderEvent.CameraFailed
import dev.dashcam.poc.domain.RecorderEvent.CameraReady
import dev.dashcam.poc.domain.RecorderEvent.Finished
import dev.dashcam.poc.domain.RecorderEvent.Progress
import dev.dashcam.poc.domain.RecorderEvent.Started
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingSessionTest {
    private val recorder = FakeVideoRecorder()
    private val repository = FakeRecordingRepository()
    private val limits = RecordingLimits(minFreeToStart = 500, minFreeToContinue = 200)

    private inner class Harness(private val test: TestScope) {
        val session = RecordingSession(recorder, repository, test.backgroundScope, limits)
        val phase get() = session.state.value.phase
        val notice get() = session.state.value.notice

        fun settle() = test.runCurrent()

        fun pass(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        fun emit(event: RecorderEvent) {
            recorder.emit(event)
            settle()
        }

        fun wanted(value: Boolean) {
            session.setCameraWanted(value)
            settle()
        }

        fun start(withAudio: Boolean = true) {
            session.start(withAudio)
            settle()
        }

        fun stop() {
            session.stop()
            settle()
        }

        fun toReady() {
            wanted(true)
            emit(CameraReady)
            assertEquals(Phase.Ready, phase)
        }

        fun toStarting() {
            toReady()
            start()
            assertEquals(Phase.Starting, phase)
        }

        fun toRecording() {
            toStarting()
            emit(Started(DRAFT, hasAudio = true))
            assertEquals(Phase.Recording(0, true), phase)
        }

        fun toStopping() {
            toRecording()
            stop()
            assertEquals(Phase.Stopping(StopReason.User, 0), phase)
        }
    }

    private fun sessionTest(block: suspend Harness.() -> Unit) = runTest {
        val harness = Harness(this)
        runCurrent()
        harness.block()
    }

    // Opening the camera

    @Test
    fun opensCameraWhenWanted() = sessionTest {
        assertEquals(Phase.CameraOff, phase)
        wanted(true)
        assertEquals(Phase.Opening, phase)
        emit(CameraReady)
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
        emit(CameraReady)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun openingTimesOutAfterTenSeconds() = sessionTest {
        wanted(true)
        pass(9_999)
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
        start(withAudio = false)
        assertEquals(listOf(DRAFT to false), recorder.started)
        emit(Started(DRAFT, hasAudio = false))
        assertEquals(Phase.Recording(0, false), phase)
        emit(Progress(DRAFT, 1_500))
        assertEquals(Phase.Recording(1_500, false), phase)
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
        emit(Started(DRAFT, true))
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
        assertEquals(Notice.StorageLowCannotStart, notice)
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
        assertEquals(Notice.StorageLowCannotStart, notice)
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
        assertEquals(Notice.StorageUnavailable, notice)

        repository.draftError = null
        repository.freeError = IllegalStateException("no storage")
        start()
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.StorageUnavailable, notice)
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
    fun leavingBeforeRecorderStartedClosesCamera() = sessionTest {
        repository.freeGate = CompletableDeferred()
        toReady()
        start()
        wanted(false)
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, recorder.closeCount)
        repository.freeGate?.complete(Unit)
        settle()
        assertEquals(0, repository.draftCount)
        assertEquals(0, recorder.started.size)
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
    fun leavingAfterRecorderStartedSavesThenClosesCamera() = sessionTest {
        toStarting()
        wanted(false)
        assertEquals(Phase.Stopping(StopReason.Background, 0), phase)
        assertEquals(0, recorder.closeCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.CameraOff, phase)
        assertEquals(1, recorder.closeCount)
        assertEquals(Notice.Saved(StopReason.Background), notice)
    }

    @Test
    fun cameraFailureWhileStarting() = sessionTest {
        toStarting()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Stopping(StopReason.CameraLost, 0), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.SourceLost))
        assertEquals(Phase.Failed(CameraProblem.Unknown), phase)
    }

    @Test
    fun cameraFailureBeforeRecorderStartedFailsAtOnce() = sessionTest {
        repository.draftGate = CompletableDeferred()
        toReady()
        start()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Failed(CameraProblem.InUse), phase)
        assertEquals(1, recorder.closeCount)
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
        assertEquals(Notice.StorageUnavailable, notice)
        repository.freeGate?.complete(Unit)
        settle()
        assertEquals(0, recorder.started.size)
    }

    // Recording

    @Test
    fun checksStorageEveryFiveSecondsOfRecording() = sessionTest {
        toRecording()
        assertEquals(1, repository.freeCheckCount)
        emit(Progress(DRAFT, 4_999))
        assertEquals(1, repository.freeCheckCount)
        emit(Progress(DRAFT, 5_000))
        emit(Progress(DRAFT, 9_999))
        assertEquals(2, repository.freeCheckCount)
        emit(Progress(DRAFT, 10_000))
        assertEquals(3, repository.freeCheckCount)
        assertIs<Phase.Recording>(phase)
    }

    @Test
    fun lowStorageStopsRecording() = sessionTest {
        toRecording()
        repository.free = 199
        emit(Progress(DRAFT, 5_000))
        assertEquals(Phase.Stopping(StopReason.LowStorage, 5_000), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Notice.Saved(StopReason.LowStorage), notice)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun lowStorageResultAfterStopIsIgnored() = sessionTest {
        toRecording()
        repository.freeGate = CompletableDeferred()
        repository.free = 0
        emit(Progress(DRAFT, 5_000))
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
        emit(Progress(DRAFT, 5_000))
        assertEquals(Phase.Recording(5_000, true), phase)
    }

    @Test
    fun leavingWhileRecordingSavesAndDoesNotResume() = sessionTest {
        toRecording()
        emit(Progress(DRAFT, 3_000))
        wanted(false)
        assertEquals(Phase.Stopping(StopReason.Background, 3_000), phase)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.CameraOff, phase)
        wanted(true)
        emit(CameraReady)
        assertEquals(Phase.Ready, phase)
        assertEquals(Notice.Saved(StopReason.Background), notice)
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun cameraFailureWhileRecordingSavesAndCanBeRetried() = sessionTest {
        toRecording()
        emit(CameraFailed(CameraProblem.InUse))
        assertEquals(Phase.Stopping(StopReason.CameraLost, 0), phase)
        assertEquals(1, recorder.stopCount)
        emit(Finished(DRAFT, FinishCause.Requested))
        assertEquals(Phase.Failed(CameraProblem.Unknown), phase)
        assertEquals(Notice.Saved(StopReason.CameraLost), notice)
        assertEquals(1, recorder.closeCount)
        session.retry()
        emit(CameraReady)
        assertEquals(Phase.Ready, phase)
    }

    @Test
    fun progressStallCountsAsCameraLost() = sessionTest {
        toRecording()
        pass(4_000)
        emit(Progress(DRAFT, 4_000))
        pass(4_999)
        assertEquals(Phase.Recording(4_000, true), phase)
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
        assertEquals(FinishCause.entries.toSet(), expected.keys)
        expected.forEach { (cause, reason) ->
            listOf(true, false).forEach { hadStarted ->
                val recorder = FakeVideoRecorder()
                val repository = FakeRecordingRepository()
                runTest {
                    val session = RecordingSession(recorder, repository, backgroundScope, limits)
                    session.setCameraWanted(true)
                    recorder.emit(CameraReady)
                    runCurrent()
                    session.start(true)
                    if (hadStarted) recorder.emit(Started(DRAFT, true))
                    runCurrent()
                    recorder.emit(Finished(DRAFT, cause))
                    runCurrent()
                    assertEquals(Notice.Saved(reason), session.state.value.notice, "$cause")
                    assertEquals(listOf(DRAFT), repository.committed)
                    val next =
                        if (reason == StopReason.CameraLost) Phase.Failed(CameraProblem.Unknown) else Phase.Ready
                    assertEquals(next, session.state.value.phase, "$cause")
                }
            }
        }
    }

    // Stopping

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
        toRecording()
        wanted(false)
        wanted(true)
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
        assertEquals(Phase.Failed(CameraProblem.Unknown), phase)
        assertEquals(1, recorder.closeCount)
        assertEquals(Notice.Saved(StopReason.User), notice)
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
        toRecording()
        wanted(false)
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
    fun commitReturningNullOrThrowingIsReportedAsNotSaved() = sessionTest {
        repository.commitKeepsFile = false
        toStopping()
        emit(Finished(DRAFT, FinishCause.NoData))
        assertEquals(Notice.NotSaved(StopReason.User), notice)
        assertEquals(Phase.Ready, phase)

        repository.commitError = IllegalStateException("rename failed")
        start()
        emit(Started("draft2", true))
        stop()
        emit(Finished("draft2", FinishCause.Requested))
        assertEquals(Notice.NotSaved(StopReason.User), notice)
        assertEquals(Phase.Ready, phase)
        assertEquals(emptyList(), repository.discarded)
    }

    // Everything else is ignored

    @Test
    fun eventsForAnotherDraftAreIgnored() = sessionTest {
        toStarting()
        emit(Started("old", true))
        assertEquals(Phase.Starting, phase)
        emit(Started(DRAFT, true))
        emit(Progress("old", 9_000))
        emit(Finished("old", FinishCause.EncoderError))
        assertEquals(Phase.Recording(0, true), phase)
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
        emit(CameraReady)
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
        emit(Started(DRAFT, true))
        emit(CameraReady)
        emit(Started(DRAFT, false))
        session.retry()
        assertEquals(Phase.Recording(0, true), phase)
    }

    @Test
    fun noticeCanBeDismissed() = sessionTest {
        toStopping()
        emit(Finished(DRAFT, FinishCause.Requested))
        session.dismissNotice()
        assertNull(notice)
        assertEquals(Phase.Ready, phase)
    }

    private companion object {
        const val DRAFT = "draft1"
    }
}
