package dev.dashcam.poc.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** From both cameras to the rear one in the middle of a trip, with a recorder that takes its time like a real one. */
@OptIn(ExperimentalCoroutinesApi::class)
class GoOnWithRearOnlyTest {
    private enum class Opening { Works, Fails, NeverAnswers, WithoutPictures, EndsAtOnce, StorageFull }

    /** Opens in 1.5 seconds, has the first picture after 0.4 and ends in 0.3. */
    private inner class SlowRecorder(private val scope: CoroutineScope) : VideoRecorder {
        private val channel = Channel<RecorderEvent>(Channel.UNLIMITED)
        override val events = channel.receiveAsFlow()

        /** What happens next, for each kind; the last one goes on. */
        val rear = ArrayDeque(listOf(Opening.Works))
        val both = ArrayDeque(listOf(Opening.Works))
        val opened = mutableListOf<CameraConfig>()
        val started = mutableListOf<Triple<String, Boolean, Boolean>>()
        var isOpen = false
        var endsRecordings = true
        var endCause = FinishCause.Requested
        var hasLowRate = true
        private var opening: Job? = null
        private var current = Opening.Works
        private var draftId: String? = null
        private var pictures: Job? = null

        /** Drafts that are still being written. */
        val writing = mutableSetOf<String>()

        fun emit(event: RecorderEvent) {
            channel.trySend(event).getOrThrow()
        }

        private fun ArrayDeque<Opening>.next(): Opening = if (size > 1) removeAt(0) else first()

        override fun openCamera(config: CameraConfig) {
            closeCamera()
            opened += config
            val isBoth = config.dualLayout != null
            current = (if (isBoth) both else rear).next()
            opening = scope.launch {
                delay(OPENS_IN)
                when (current) {
                    Opening.NeverAnswers -> Unit
                    Opening.Fails -> emit(RecorderEvent.CameraFailed(CameraProblem.InUse))
                    else -> {
                        isOpen = true
                        val rate = 15.takeIf { config.pictureRate == PictureRate.Low && hasLowRate }
                        val zoom = ZoomCapabilities(1f, 10f, hasWideLens = !isBoth)
                        emit(RecorderEvent.CameraReady(zoom, rate, usesBothCameras = isBoth))
                    }
                }
            }
        }

        override fun setZoomRatio(ratio: Float) = Unit

        override fun closeCamera() {
            opening?.cancel()
            isOpen = false
            stop()
        }

        override fun start(draft: RecordingDraft, withAudio: Boolean, isMuted: Boolean, clipLength: Duration?) {
            check(isOpen)
            started += Triple(draft.id, withAudio, isMuted)
            draftId = draft.id
            writing += draft.id
            emit(RecorderEvent.Started(draft.id, if (isMuted) RecordedSound.Muted else RecordedSound.On))
            when (current) {
                Opening.EndsAtOnce -> end(FinishCause.EncoderError)
                Opening.StorageFull -> end(FinishCause.StorageFull)
                Opening.WithoutPictures -> Unit
                else -> pictures = scope.launch {
                    delay(FIRST_PICTURE_IN)
                    var durationMs = 0L
                    while (true) {
                        delay(200)
                        durationMs += 200
                        val sound = if (settings.value.recordSound) RecordedSound.On else RecordedSound.Muted
                        emit(RecorderEvent.Progress(draft.id, durationMs, sound))
                    }
                }
            }
        }

        override fun setMuted(muted: Boolean) = Unit

        override fun stop() {
            pictures?.cancel()
            if (endsRecordings) end(endCause)
        }

        private fun end(cause: FinishCause) {
            val id = draftId ?: return
            draftId = null
            scope.launch {
                delay(ENDS_IN)
                writing -= id
                emit(RecorderEvent.Finished(id, cause))
            }
        }
    }

    private val settings =
        MutableStateFlow(AppSettings(cameraMode = CameraMode.FrontAndRear, dualLayout = DualLayout.Inset))
    private val background = FakeBackgroundCapture()
    private val repository = FakeRecordingRepository().apply { free = 1_000 }
    private val limits = RecordingLimits(minFreeToStart = 500, minFreeToContinue = 200, cleanBelow = 400, cleanUntil = 600)

    private inner class Harness(val test: TestScope) {
        val recorder = SlowRecorder(test.backgroundScope)
        val states = mutableListOf<SessionState>()
        val session = RecordingSession(
            recorder,
            repository,
            background,
            VideoCleanup(
                repository,
                FakeSettingsRepository(settings),
                FakeCleanupStore(),
                test.backgroundScope,
                object : Clock {
                    override fun now() = Instant.parse("2026-12-23T12:00:00Z")
                },
                { TimeZone.UTC },
            ),
            settings,
            test.backgroundScope,
            limits,
            timeSource = test.testScheduler.timeSource,
        )
        val state get() = session.state.value
        val nowMs get() = test.testScheduler.currentTime

        fun pass(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        fun record(ms: Long = 10_000) {
            test.backgroundScope.launch { session.state.collect { states += it } }
            session.setCameraWanted(true)
            pass(OPENS_IN)
            assertEquals(Phase.Ready, state.phase)
            session.start(canRecordSound = true)
            pass(FIRST_PICTURE_IN + ms)
            assertEquals(ms, assertIs<Phase.Recording>(state.phase).elapsedMs)
            states.clear()
        }

        fun change(rate: Int? = null) {
            session.goOnWithRearOnly(rate)
            test.runCurrent()
        }

        fun leave() {
            session.setAppVisible(false)
            session.setCameraWanted(false)
            test.runCurrent()
        }

        fun stop() {
            session.stop()
            test.runCurrent()
        }

        /** How long it takes until the recording goes on or ends. */
        fun awaitOutcome(): Long {
            val begunMs = nowMs
            while (state.isStartingAgain) {
                pass(50)
                assertTrue(nowMs - begunMs < 30_000, "Never over")
            }
            return nowMs - begunMs
        }

        /** Every clip is saved, and none while something still wrote to it. */
        fun assertSaved(vararg ids: String) {
            assertEquals(ids.toList(), repository.committed.filter { it !in repository.emptyClips })
            assertEquals(emptyList(), savedTooEarly)
        }

        val savedTooEarly = mutableListOf<String>()

        init {
            repository.onCommit = { if (it in recorder.writing) savedTooEarly += it }
        }
    }

    private fun changeTest(block: suspend Harness.() -> Unit) = runTest {
        Harness(this).apply { test.runCurrent() }.block()
    }

    private val rearConfig = CameraConfig(VideoQuality.High, Zoom.Ratio(1f))
    private val bothConfig = rearConfig.copy(dualLayout = DualLayout.Inset)

    @Test
    fun theTripGoesOnWithTheRearCamera() = changeTest {
        record(60_000)
        repository.nextStartMs = 62_000
        change()
        assertEquals(Phase.Starting to Restart.VeryHot, state.phase to state.restart)
        assertEquals(60_000L, state.tripMs, "The timer does not begin anew")
        assertEquals(TRIP + 60_000, state.recordingStartMs, "A moment saved now is at the end of the first part")
        assertTrue(state.canStop)

        val tookMs = awaitOutcome()
        assertEquals(ENDS_IN + OPENS_IN + FIRST_PICTURE_IN + 200, tookMs)
        assertEquals(listOf(bothConfig, rearConfig), recorder.opened)
        val recording = assertIs<Phase.Recording>(state.phase)
        assertTrue(recording.elapsedMs < 1_000, "Or the storage would not be looked at for a minute")
        assertEquals(60_000 + recording.elapsedMs, state.tripMs)
        assertEquals(TRIP to TRIP + 62_000, state.currentTripId to state.recordingStartMs)
        assertEquals(Notice.FrontCameraOff(missingSeconds = 2), state.notice)
        assertTrue(state.isFrontCameraOff)
        assertNull(state.restart)
        assertTrue(states.none { it.phase is Phase.Stopping })
        assertEquals(0, background.releaseCount)
        assertSaved("draft1")

        pass(5_000)
        stop()
        pass(ENDS_IN)
        assertSaved("draft1", "draft2")
        assertEquals(Notice.Saved(StopReason.User), state.notice)
        assertFalse(state.isFrontCameraOff)
        assertEquals(0L, state.tripMs)
        assertEquals(bothConfig, recorder.opened.last(), "The next recording uses both again")
        pass(OPENS_IN)
        assertEquals(Phase.Ready, state.phase)
        assertEquals(1, background.releaseCount)
    }

    @Test
    fun itGoesOnBehindAnotherApp() = changeTest {
        record()
        leave()
        change()
        awaitOutcome()
        assertIs<Phase.Recording>(state.phase)
        assertEquals(0, background.releaseCount)
    }

    @Test
    fun leavingInTheMiddleOfItDoesNotEndIt() = changeTest {
        for (waitMs in listOf(0L, 200L, 1_000L, 2_000L)) {
            record()
            change()
            pass(waitMs)
            leave()
            awaitOutcome()
            assertIs<Phase.Recording>(state.phase, "after $waitMs ms")
            stop()
            pass(ENDS_IN)
            session.setAppVisible(true)
        }
    }

    @Test
    fun withoutPermitLeavingEndsItAndEverythingIsSaved() {
        background.isAvailable = false
        for (waitMs in listOf(0L, 200L, 1_000L, 2_000L)) {
            repository.committed.clear()
            repository.draftCount = 0
            changeTest {
                record()
                change()
                pass(waitMs)
                leave()
                pass(ENDS_IN)
                assertEquals(Notice.Saved(StopReason.Background), state.notice, "after $waitMs ms")
                assertEquals("draft1", repository.committed.first())
                assertEquals(emptyList(), savedTooEarly)
                assertFalse(recorder.isOpen)
            }
        }
    }

    @Test
    fun oneCameraOrOneFileIsLeftAlone() {
        val alone = AppSettings(cameraMode = CameraMode.RearOnly)
        val oneFile = settings.value.copy(clipLength = ClipLength.DoNotSplit)
        for (chosen in listOf(alone, oneFile)) {
            settings.value = chosen
            changeTest {
                record()
                assertFalse(session.canGoOnWithRearOnly)
                change()
                assertIs<Phase.Recording>(state.phase)
                assertEquals(1, recorder.opened.size)
            }
        }
    }

    @Test
    fun aPhoneThatCannotUseBothHasNothingToChange() = changeTest {
        record()
        // What the recorder says when it had to do with one camera.
        assertTrue(session.canGoOnWithRearOnly)
        stop()
        pass(ENDS_IN)
        recorder.emit(RecorderEvent.CameraReopens)
        recorder.emit(RecorderEvent.CameraReady(ZoomCapabilities(1f, 10f, hasWideLens = true)))
        test.runCurrent()
        session.start(canRecordSound = true)
        pass(10_000)
        assertIs<Phase.Recording>(state.phase)
        assertFalse(session.canGoOnWithRearOnly)
    }

    @Test
    fun itHappensOnlyOnceInARecordingButAgainInTheNext() = changeTest {
        record()
        change()
        awaitOutcome()
        pass(10_000)
        assertFalse(session.canGoOnWithRearOnly)
        change()
        assertEquals(2, recorder.opened.size)
        stop()
        pass(ENDS_IN + OPENS_IN)
        session.start(canRecordSound = true)
        pass(10_000)
        assertTrue(session.canGoOnWithRearOnly)
    }

    @Test
    fun withLittleSpaceItWaits() = changeTest {
        record(ms = 4_800)
        assertFalse(session.canGoOnWithRearOnly, "Nobody has looked yet")
        repository.free = 399
        pass(600)
        assertFalse(session.canGoOnWithRearOnly)
        repository.free = 400
        pass(5_200)
        assertTrue(session.canGoOnWithRearOnly)

        repository.freeError = IllegalStateException("gone")
        pass(5_200)
        assertFalse(session.canGoOnWithRearOnly)
        repository.freeError = null
        repository.freeGate = CompletableDeferred()
        pass(5_200)
        assertFalse(session.canGoOnWithRearOnly, "It is being looked at")
        repository.freeGate!!.complete(Unit)
        test.runCurrent()
        assertTrue(session.canGoOnWithRearOnly)
    }

    @Test
    fun theStorageIsLookedAtSoonAfterwards() = changeTest {
        record(600_000)
        change()
        awaitOutcome()
        repository.free = 100
        pass(4_800)
        assertEquals(StopReason.LowStorage, assertIs<Phase.Stopping>(state.phase).reason)
        pass(ENDS_IN)
        assertSaved("draft1", "draft2")
    }

    @Test
    fun theRearCameraIsTriedAgain() = changeTest {
        recorder.rear.addFirst(Opening.Fails)
        record()
        change()
        awaitOutcome()
        assertEquals(listOf(bothConfig, rearConfig, rearConfig), recorder.opened)
        assertEquals(Notice.FrontCameraOff(missingSeconds = 5), state.notice)
        pass(1_000)
        stop()
        pass(ENDS_IN + OPENS_IN)
        assertEquals(Phase.Ready, state.phase, "The failure is over")
    }

    /** A recording that would have gone on must not end because of this. */
    @Test
    fun ifTheRearCameraNeverWorksBothRecordAgain() {
        for (failure in listOf(Opening.Fails, Opening.NeverAnswers, Opening.WithoutPictures, Opening.EndsAtOnce)) {
            repository.committed.clear()
            repository.draftCount = 0
            repository.emptyClips.clear()
            changeTest {
                recorder.rear[0] = failure
                record()
                leave()
                repository.emptyClips += (2..9).map { "draft$it" }
                change()
                val tookMs = awaitOutcome()
                assertTrue(tookMs <= 20_000, "$failure took $tookMs")
                assertIs<Phase.Recording>(state.phase, "$failure")
                val missing = assertIs<Notice.BothCamerasAgain>(state.notice).missingSeconds
                assertTrue(missing in (tookMs / 1_000 - 1)..(tookMs / 1_000 + 1), "$failure: $missing of $tookMs")
                assertFalse(state.isFrontCameraOff)
                assertEquals(bothConfig, recorder.opened.last())
                assertTrue(recorder.opened.count { it == rearConfig } in 2..4, "$failure")
                assertTrue(states.none { it.phase is Phase.Stopping })
                assertSaved("draft1")

                pass(200_000)
                assertFalse(session.canGoOnWithRearOnly, "No second try")
                assertIs<Phase.Recording>(state.phase)
                stop()
                pass(ENDS_IN)
                assertEquals(emptyList(), savedTooEarly)
                assertTrue(repository.committed.containsAll(recorder.started.map { it.first }), "$failure")
                assertEquals(Notice.Saved(StopReason.User), state.notice)
            }
        }
    }

    @Test
    fun ifNoCameraWorksAnyMoreEverythingIsSavedAndTold() {
        for (failure in listOf(Opening.Fails, Opening.NeverAnswers, Opening.WithoutPictures, Opening.EndsAtOnce)) {
            repository.committed.clear()
            repository.draftCount = 0
            changeTest {
                recorder.rear[0] = failure
                record()
                recorder.both[0] = failure
                change()
                val tookMs = awaitOutcome()
                assertTrue(tookMs <= 20_000, "$failure took $tookMs")
                pass(ENDS_IN)
                assertEquals(Notice.Saved(StopReason.CameraLost), state.notice, "$failure")
                val problem = if (failure == Opening.Fails) CameraProblem.InUse else CameraProblem.Timeout
                assertEquals(Phase.Failed(problem), state.phase, "$failure")
                assertEquals("draft1", repository.committed.first())
                assertEquals(emptyList(), savedTooEarly)
                assertFalse(recorder.isOpen)
            }
        }
    }

    @Test
    fun aCameraErrorWhileTheOldRecordingEndsChangesNothing() = changeTest {
        record()
        recorder.endCause = FinishCause.SourceLost
        change()
        recorder.emit(RecorderEvent.CameraFailed(CameraProblem.FrontCamera))
        test.runCurrent()
        recorder.endCause = FinishCause.Requested
        assertEquals(ENDS_IN + OPENS_IN + FIRST_PICTURE_IN + 200, awaitOutcome())
        assertEquals(Notice.FrontCameraOff(missingSeconds = 2), state.notice)
    }

    /** The recorder can open both again for a reason of its own, just when they are not wanted any more. */
    @Test
    fun whatTheOldCamerasSayLateIsNotTakenForTheRearOne() = changeTest {
        record()
        change()
        pass(ENDS_IN)
        assertEquals(rearConfig, recorder.opened.last())
        recorder.emit(RecorderEvent.CameraReady(ZoomCapabilities(1f, 10f, false), usesBothCameras = true))
        test.runCurrent()
        assertEquals(1, recorder.started.size)
        awaitOutcome()
        assertTrue(state.isFrontCameraOff)
    }

    @Test
    fun ifTheOldRecordingDoesNotEndNoOtherOneIsBegun() = changeTest {
        record()
        recorder.endsRecordings = false
        change()
        assertEquals(5_000L, awaitOutcome())
        assertEquals(StopReason.Error, assertIs<Phase.Stopping>(state.phase).reason)
        pass(5_000)
        assertEquals(Notice.Saved(StopReason.Error), state.notice)
        assertEquals(listOf("draft1"), repository.committed)
        assertEquals(1, recorder.started.size)
    }

    @Test
    fun fullStorageEndsItInsteadOfAnotherTry() = changeTest {
        record()
        recorder.endCause = FinishCause.StorageFull
        change()
        assertEquals(ENDS_IN, awaitOutcome())
        assertEquals(Notice.Saved(StopReason.LowStorage), state.notice)
        assertSaved("draft1")
    }

    @Test
    fun fullStorageInTheNewRecordingEndsItToo() = changeTest {
        recorder.rear[0] = Opening.StorageFull
        record()
        change()
        awaitOutcome()
        assertEquals(Notice.Saved(StopReason.LowStorage), state.notice)
        assertEquals(1, recorder.opened.count { it == rearConfig })
        assertSaved("draft1", "draft2")
    }

    @Test
    fun withoutADraftWhatThereIsIsSaved() = changeTest {
        record()
        repository.draftError = IllegalStateException("gone")
        change()
        awaitOutcome()
        assertEquals(Notice.Saved(StopReason.Error), state.notice)
        assertSaved("draft1")
    }

    @Test
    fun oneFailureOfTheStorageIsForgiven() = changeTest {
        record()
        repository.draftError = IllegalStateException("gone")
        change()
        pass(ENDS_IN + OPENS_IN)
        repository.draftError = null
        awaitOutcome()
        assertIs<Phase.Recording>(state.phase)
        assertTrue(state.isFrontCameraOff)
        assertEquals(1, recorder.opened.count { it == rearConfig })
        stop()
        pass(ENDS_IN)
        assertSaved("draft1", "draft2")
    }

    @Test
    fun storageThatNeverAnswersDoesNotHoldItUpForever() = changeTest {
        record()
        repository.draftGate = CompletableDeferred()
        change()
        assertTrue(awaitOutcome() <= 21_000)
        assertIs<Notice.Saved>(state.notice)
        assertSaved("draft1")
    }

    @Test
    fun stopWorksFromTheFirstMomentToTheLast() {
        for (waitMs in 0L..2_400L step 100) {
            repository.committed.clear()
            repository.draftCount = 0
            changeTest {
                record()
                change()
                pass(waitMs)
                val isOver = !state.isStartingAgain
                assertTrue(state.canStop)
                val tripMs = state.tripMs
                stop()
                assertFalse(state.canStop)
                (state.phase as? Phase.Stopping)?.let { assertEquals(tripMs, state.tripMs) }
                val openings = recorder.opened.size
                pass(ENDS_IN)
                assertEquals(Notice.Saved(StopReason.User), state.notice, "after $waitMs ms")
                assertEquals("draft1", repository.committed.first())
                assertEquals(recorder.started.map { it.first }, repository.committed, "after $waitMs ms")
                assertEquals(emptyList(), savedTooEarly, "after $waitMs ms")
                pass(30_000)
                assertEquals(Phase.Ready, state.phase, "after $waitMs ms")
                assertEquals(bothConfig, recorder.opened.last())
                assertTrue(recorder.opened.size <= openings + 1, "Nothing else is tried")
                assertEquals(waitMs >= 2_400, isOver)
            }
        }
    }

    @Test
    fun stopWhileItTriesAgainWorksToo() {
        for (waitMs in listOf(1_900L, 2_500L, 3_500L, 12_000L)) {
            repository.committed.clear()
            repository.draftCount = 0
            changeTest {
                recorder.rear[0] = Opening.Fails
                record()
                change()
                pass(waitMs)
                assertTrue(state.isStartingAgain, "$waitMs")
                stop()
                pass(30_000)
                assertEquals(Notice.Saved(StopReason.User), state.notice)
                assertEquals(Phase.Ready, state.phase, "after $waitMs ms")
                assertEquals("draft1", repository.committed.first())
            }
        }
    }

    @Test
    fun turnedOffSoundStaysOffAndCanComeBack() = changeTest {
        record()
        settings.value = settings.value.copy(recordSound = false)
        pass(400)
        change()
        awaitOutcome()
        assertEquals(Triple("draft2", true, true), recorder.started.last())
        assertEquals(Sound.Muted, assertIs<Phase.Recording>(state.phase).sound)
        settings.value = settings.value.copy(recordSound = true)
        pass(400)
        assertEquals(Sound.On, assertIs<Phase.Recording>(state.phase).sound)
    }

    @Test
    fun theViewStaysThatOfTheMainLens() = changeTest {
        settings.value = settings.value.copy(zoom = Zoom.WideLens)
        // As at a launch with that choice.
        val session = Harness(test)
        test.runCurrent()
        session.record()
        assertEquals(Zoom.Ratio(1f), session.state.zoom?.current)
        session.change()
        session.awaitOutcome()
        assertEquals(rearConfig, session.recorder.opened.last())
        assertEquals(Zoom.Ratio(1f), session.state.zoom?.current)
        session.stop()
        session.pass(ENDS_IN)
        assertEquals(Zoom.WideLens, session.recorder.opened.last().zoom, "Still the wish")
    }

    @Test
    fun afterwardsTheWantedLensIsOpenedAlsoIfOnlyTheRearCameraIsWantedNow() = changeTest {
        settings.value = settings.value.copy(zoom = Zoom.WideLens)
        val session = Harness(test)
        test.runCurrent()
        session.record()
        session.change()
        session.awaitOutcome()
        settings.value = settings.value.copy(cameraMode = CameraMode.RearOnly)
        session.stop()
        session.pass(ENDS_IN)
        assertEquals(rearConfig.copy(zoom = Zoom.WideLens), session.recorder.opened.last())
    }

    @Test
    fun theZoomStaysAlsoIfItIsChangedMeanwhile() = changeTest {
        record()
        session.setZoom(Zoom.Ratio(2f))
        change()
        pass(ENDS_IN)
        assertEquals(Zoom.Ratio(2f), recorder.opened.last().zoom)
        session.setZoom(Zoom.Ratio(3f))
        awaitOutcome()
        assertEquals(Zoom.Ratio(3f), state.zoom?.current)
    }

    @Test
    fun theRearCameraHasFewerPicturesIfItCan() = changeTest {
        record()
        change(rate = 15)
        awaitOutcome()
        assertEquals(rearConfig.copy(pictureRate = PictureRate.Low, isRateAutomatic = true), recorder.opened.last())
        assertEquals(CoolRate(15, isUsed = true), state.coolRate)
    }

    @Test
    fun aRearCameraWithoutThatRateSaysNothingAboutBoth() = changeTest {
        recorder.hasLowRate = false
        record()
        session.setAutomaticRate(15)
        change(rate = 15)
        awaitOutcome()
        assertEquals(CoolRate(15, isUsed = false), state.coolRate, "For the next recording")
    }

    @Test
    fun theUsersOwnRateStays() = changeTest {
        settings.value = settings.value.copy(pictureRate = PictureRate.Low)
        record()
        change(rate = null)
        awaitOutcome()
        assertEquals(rearConfig.copy(pictureRate = PictureRate.Low), recorder.opened.last())
    }

    @Test
    fun aRestartForMissingPicturesIsCountedByItself() = changeTest {
        record(1_000)
        // The recorder found out at the end of the recording, and opens the cameras in the usual way.
        recorder.emit(RecorderEvent.CameraReopens)
        recorder.emit(RecorderEvent.Finished("draft1", FinishCause.NothingAtLowRate))
        test.runCurrent()
        assertEquals(Restart.NoPictures, state.restart)
        recorder.stop()
        recorder.emit(
            RecorderEvent.CameraReady(ZoomCapabilities(1f, 10f, hasWideLens = false), usesBothCameras = true),
        )
        pass(10_000)
        assertEquals(Notice.StartedAgain, state.notice)
        assertTrue(session.canGoOnWithRearOnly)
        change()
        awaitOutcome()
        assertIs<Notice.FrontCameraOff>(state.notice)
        assertNotEquals(0L, state.earlierMs)
    }

    private companion object {
        const val OPENS_IN = 1_500L
        const val FIRST_PICTURE_IN = 400L
        const val ENDS_IN = 300L
    }
}
