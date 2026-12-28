package dev.dashcam.poc.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class MomentKeeperTest {
    private val session = MutableStateFlow(SessionState(Phase.Ready))
    private val repository = FakeRecordingRepository()
    private val store = FakeMomentStore()
    private val newsStore = FakeMomentNewsStore()
    private val problems = mutableListOf<Throwable>()

    private inner class Harness(val test: TestScope) {
        val moments = Moments(store, problems::add)
        val cleanup = VideoCleanup(
            repository,
            FakeSettingsRepository(),
            FakeCleanupStore(),
            test.backgroundScope,
            object : Clock {
                override fun now() = Instant.fromEpochMilliseconds(1_000_000_000)
            },
            { TimeZone.UTC },
        )
        val keeper = MomentKeeper(session, repository, cleanup, moments, newsStore, test.backgroundScope)
            .also { test.runCurrent() }
        val state get() = keeper.state.value

        /** [startMs] is counted from the start of the trip, and is only another one after a restart. */
        fun show(phase: Phase, tripId: Long? = TRIP, startMs: Long = 0) {
            session.value = SessionState(phase, currentTripId = tripId, recordingStartMs = tripId?.plus(startMs))
            test.runCurrent()
        }

        fun record(elapsedMs: Long, startMs: Long = 0) =
            show(Phase.Recording(elapsedMs, Sound.On, continuesInBackground = true), startMs = startMs)

        fun recordOneFile(elapsedMs: Long) {
            record(elapsedMs)
            session.value = session.value.copy(isOneFile = true)
        }

        fun tap() {
            keeper.save(MomentCause.Button)
            test.runCurrent()
        }

        fun after(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        suspend fun deleteWhatMayGo(runningTripId: Long?) {
            repository.free = 0
            cleanup.makeRoom(below = Long.MAX_VALUE, until = Long.MAX_VALUE, runningTripId, { _, _ -> true }) {}
        }

        suspend fun saved() = moments.byTrip.first()[TRIP].orEmpty()
    }

    private fun keeperTest(block: suspend Harness.() -> Unit) = runTest { Harness(this).block() }

    private fun clip(id: String, startMs: Long, tripId: Long = TRIP) =
        recording(id, createdAtEpochMs = tripId + startMs, durationMs = 60_000).copy(tripId = tripId)

    @Test
    fun withoutARecordingNothingIsSaved() = keeperTest {
        for (phase in listOf(Phase.CameraOff, Phase.Ready, Phase.Failed(CameraProblem.InUse))) {
            show(phase, tripId = null)
            tap()
        }
        assertNull(state)
        assertEquals(emptyList(), saved())
        assertEquals(0, store.writeCount)
    }

    @Test
    fun theTimeIsThatOfTheVideoAlsoWhileItIsBeingSaved() = keeperTest {
        record(95_000)
        tap()
        show(Phase.Stopping(StopReason.User, elapsedMs = 200_000))
        tap()
        assertEquals(listOf(TRIP + 95_000, TRIP + 200_000), saved().map { it.timeMs })
    }

    @Test
    fun aRecordingThatStartsAgainHasItsClipsBeforeAndAfterInTheMoment() = keeperTest {
        val before = clip("before", 0).copy(durationMs = 4_700)
        val after = clip("after", 5_600)
        record(elapsedMs = 0)
        tap()
        show(Phase.Starting)
        tap()
        show(Phase.Starting, startMs = 5_600)
        tap()
        assertEquals(TRIP to TRIP + 35_600, saved().single().let { it.timeMs to it.untilMs })
        assertTrue(moments.claim(before) && moments.claim(after))

        // Much later, the time is still that of the clips.
        record(elapsedMs = 100_000, startMs = 5_600)
        tap()
        assertEquals(TRIP + 105_600, saved().last().timeMs)
    }

    @Test
    fun aTapWhileALongRecordingStartsAgainIsBetweenItsClips() = keeperTest {
        val before = clip("before", 2_340_000)
        val beginning = clip("beginning", 0)
        val after = clip("after", 2_403_000)
        // The state while it starts again: from the end of the old recording on.
        show(Phase.Starting, startMs = 2_400_000)
        tap()
        show(Phase.Starting, startMs = 2_403_000)
        record(elapsedMs = 200, startMs = 2_403_000)
        assertEquals(TRIP + 2_400_000, saved().single().timeMs)
        assertTrue(moments.claim(before) && moments.claim(after))
        assertFalse(moments.claim(beginning))
        assertEquals(MomentState.Saved(TRIP + 2_400_000), state)
    }

    @Test
    fun aTapBeforeThereIsAnythingToSaveCountsOnceItRecords() = keeperTest {
        show(Phase.Starting, tripId = null)
        tap()
        assertEquals(MomentState.Saving, state)
        after(10_000)
        assertEquals(emptyList(), saved())
        assertEquals(MomentState.Saving, state)
        show(Phase.Starting)
        assertEquals(TRIP, saved().single().timeMs)
        assertEquals(MomentState.Saving, state)
        record(5_000)
        assertEquals(MomentState.Saved(TRIP), state)
    }

    @Test
    fun withoutAnyPictureItIsNotCalledSaved() = keeperTest {
        record(elapsedMs = 0)
        tap()
        after(60_000)
        assertEquals(MomentState.Saving, state)
        assertEquals(1, saved().size, "It counts all the same")
        // The camera gave nothing, and the recording begins again.
        show(Phase.Starting)
        show(Phase.Starting, startMs = 5_600)
        record(elapsedMs = 0, startMs = 5_600)
        assertEquals(MomentState.Saving, state)
        record(elapsedMs = 40, startMs = 5_600)
        assertEquals(MomentState.Saved(TRIP), state)
        after(5_000)
        assertNull(state)
    }

    @Test
    fun ifThereNeverIsAPictureNothingIsCalledSaved() = keeperTest {
        moments.load()
        repository.recordings.value = emptyList()
        repository.unlistedTrips = setOf(TRIP)
        record(elapsedMs = 0)
        tap()
        repository.unlistedTrips = emptySet()
        show(Phase.Ready, tripId = null)
        assertNull(state)
        after(60_000)
        assertNull(state)
        assertEquals(emptyList(), saved())
    }

    @Test
    fun aTapDuringAStartThatIsGivenUpIsForgotten() = keeperTest {
        show(Phase.Starting, tripId = null)
        tap()
        show(Phase.Ready, tripId = null)
        assertNull(state)
        show(Phase.Starting, tripId = null)
        record(1_000)
        assertNull(state)
        assertEquals(emptyList(), saved())
    }

    @Test
    fun savedMeansThatTheClipsAreKeptAndItIsWrittenDown() = keeperTest {
        val gate = CompletableDeferred<Unit>()
        store.writeGate = CompletableDeferred()
        repository.onKeepMoments = {
            gate.await()
            true
        }
        record(5_000)
        tap()
        assertEquals(MomentState.Saving, state)
        store.writeGate?.complete(Unit)
        after(0)
        assertEquals(1, store.files.size)
        assertEquals(MomentState.Saving, state)
        gate.complete(Unit)
        after(0)
        assertEquals(MomentState.Saved(TRIP + 5_000), state)
        after(4_999)
        assertEquals(MomentState.Saved(TRIP + 5_000), state)
        after(1)
        assertNull(state)
    }

    @Test
    fun whatFailsIsTriedAgainAndNeverCalledSaved() = keeperTest {
        store.writeError = IllegalStateException("full")
        record(5_000)
        tap()
        assertEquals(MomentState.Incomplete, state)
        val attempts = mutableListOf(store.writeCount)
        for (pause in listOf(1_000L, 5_000L, 30_000L, 600_000L)) {
            after(pause)
            attempts += store.writeCount
        }
        assertEquals(listOf(1, 2, 3, 4, 4), attempts)
        repository.recordings.value = listOf(clip("a", 0))
        after(0)
        assertEquals(5, store.writeCount, "A new clip is another occasion")
        assertEquals(MomentState.Incomplete, state)
        store.writeError = null
        repository.recordings.value = listOf(clip("a", 0), clip("b", 60_000))
        after(0)
        assertEquals(MomentState.Saved(TRIP + 5_000), state)
    }

    @Test
    fun aClipThatCannotBeKeptIsNotCalledSavedEither() = keeperTest {
        repository.onKeepMoments = { false }
        record(5_000)
        tap()
        assertEquals(MomentState.Incomplete, state)
        repository.onKeepMoments = { true }
        after(1_000)
        assertEquals(MomentState.Saved(TRIP + 5_000), state)
    }

    @Test
    fun aClipThatIsLockedWhileTheMarkIsBeingWrittenIsNoFailure() = keeperTest {
        store.writeGate = CompletableDeferred()
        repository.onKeepMoments = { moments.claim(clip("a", 0)) }
        record(5_000)
        tap()
        assertEquals(MomentState.Saving, state)
        store.writeGate?.complete(Unit)
        after(0)
        assertEquals(MomentState.Saved(TRIP + 5_000), state)
        assertEquals(setOf("a"), saved().single().lockedClips)
    }

    @Test
    fun finishedClipsCannotBeDeletedFromTheFirstInstant() = keeperTest {
        repository.recordings.value = listOf(clip("before", 0), clip("around", 60_000), clip("other", 0, tripId = 500))
        moments.load()
        repository.onKeepMoments = { false }
        record(125_000)
        keeper.save(MomentCause.Button)
        deleteWhatMayGo(TRIP)
        assertEquals(listOf("other", "before"), repository.deleted)
    }

    @Test
    fun onceKeptAClipIsNoLongerHeld() = keeperTest {
        repository.recordings.value = listOf(clip("around", 0))
        moments.load()
        record(65_000)
        tap()
        repository.recordings.value = listOf(clip("around", 0).copy(isKept = true))
        after(0)
        // The user releases it, which the real repository also tells the moment.
        moments.free(clip("around", 0))
        repository.recordings.value = listOf(clip("around", 0))
        after(0)
        deleteWhatMayGo(runningTripId = null)
        assertEquals(listOf("around"), repository.deleted)
    }

    @Test
    fun thatAllOfARecordingWasKeptIsToldOnce() = keeperTest {
        record(5_000)
        tap()
        assertEquals(OneFileNews.NotNeeded, keeper.oneFileNews.value)
        session.value = session.value.copy(isOneFile = true)
        tap()
        assertEquals(OneFileNews.Due to OneFileNews.Due, keeper.oneFileNews.value to newsStore.stored)
        keeper.confirmOneFileNews()
        tap()
        assertEquals(OneFileNews.Known to OneFileNews.Known, keeper.oneFileNews.value to newsStore.stored)
    }

    @Test
    fun whatKeepsAllOfARecordingCanBeTakenBack() = keeperTest {
        moments.load()
        record(5_000)
        session.value = session.value.copy(isOneFile = true)
        tap()
        val clip = clip("all", 0)
        assertTrue(moments.mayNeed(clip))
        keeper.takeBackOneFile()
        after(0)
        assertNull(state)
        assertEquals(emptyList(), saved())
        assertFalse(moments.mayNeed(clip))
        assertEquals(OneFileNews.NotNeeded to OneFileNews.NotNeeded, keeper.oneFileNews.value to newsStore.stored)
        assertEquals(emptyMap(), Moments(store, problems::add).apply { load() }.byTrip.first())

        // A clip that was finished at that very moment, and locked.
        tap()
        assertTrue(moments.claim(clip))
        keeper.takeBackOneFile()
        after(0)
        assertEquals(listOf("all" to false), repository.keptChanges)

        // After the recording it is too late, and everything stays kept.
        tap()
        show(Phase.Ready, tripId = null)
        keeper.takeBackOneFile()
        after(0)
        assertEquals(1, saved().size)
        assertEquals(OneFileNews.Due, keeper.oneFileNews.value)
    }

    @Test
    fun takingBackNeverTouchesAnEarlierMoment() = anEarlierMomentStaysAfter(1_800_000)

    @Test
    fun takingBackNeverTouchesAMomentThatOnlyGoesOn() = anEarlierMomentStaysAfter(10_000)

    private fun anEarlierMomentStaysAfter(pauseMs: Long) = keeperTest {
        moments.load()
        recordOneFile(5_000)
        tap()
        val clip = clip("all", 0)
        assertTrue(keeper.canTakeBackOneFile.value)
        assertTrue(moments.claim(clip))
        recordOneFile(5_000 + pauseMs)
        tap()
        assertFalse(keeper.canTakeBackOneFile.value)
        val before = saved()
        keeper.takeBackOneFile()
        after(0)
        assertEquals(before, saved())
        assertEquals(setOf("all"), before.first().lockedClips)
        assertTrue(moments.mayNeed(clip))
        assertEquals(emptyList(), repository.keptChanges)
        assertEquals(OneFileNews.Due, keeper.oneFileNews.value, "It still has to be explained")
    }

    @Test
    fun aTapRightAfterTakingBackCountsAgain() = keeperTest {
        moments.load()
        recordOneFile(5_000)
        tap()
        keeper.takeBackOneFile()
        assertEquals(emptyList(), saved(), "At once")
        keeper.save(MomentCause.Button)
        assertTrue(keeper.canTakeBackOneFile.value)
        after(0)
        assertEquals(1, saved().size)
        assertEquals(1, Moments(store, problems::add).apply { load() }.byTrip.first().getValue(TRIP).size)
    }

    @Test
    fun aRecordingThatIsSplitHasNothingToTakeBack() = keeperTest {
        record(5_000)
        tap()
        assertFalse(keeper.canTakeBackOneFile.value)
        keeper.takeBackOneFile()
        after(0)
        assertEquals(1, saved().size)
    }

    @Test
    fun theNewsIsNotForgottenIfItIsSavedBeforeItWasRead() {
        newsStore.readGate = CompletableDeferred()
        keeperTest {
            session.value = SessionState(Phase.Recording(5_000, Sound.On, true), currentTripId = TRIP, recordingStartMs = TRIP, isOneFile = true)
            tap()
            assertNull(keeper.oneFileNews.value)
            newsStore.readGate?.complete(Unit)
            after(0)
            assertEquals(OneFileNews.Due, newsStore.stored)
        }
    }

    @Test
    fun severalTapsAreOneMoment() = keeperTest {
        for (elapsedMs in 10_000L..30_000L step 5_000) {
            record(elapsedMs)
            tap()
        }
        assertEquals(TRIP + 10_000 to TRIP + 60_000, saved().single().let { it.timeMs to it.untilMs })
        assertEquals(MomentState.Saved(TRIP + 10_000), state)
        after(5_000)
        assertNull(state)
    }

    @Test
    fun theEndOfTheRecordingEndsTheMessageButNotTheAttempts() = keeperTest {
        store.writeError = IllegalStateException("full")
        record(5_000)
        tap()
        show(Phase.Ready, tripId = null)
        assertNull(state)
        store.writeError = null
        after(1_000)
        assertNull(state)
        assertEquals(1, store.files.size)
    }

    @Test
    fun theMarksGoWithTheLastVideoOfTheTrip() = keeperTest {
        moments.load()
        repository.recordings.value = listOf(clip("a", 0), clip("b", 60_000))
        record(65_000)
        tap()
        show(Phase.Ready, tripId = null)
        repository.recordings.value = listOf(clip("b", 60_000))
        after(0)
        assertEquals(1, saved().size)
        repository.unlistedTrips = setOf(TRIP)
        repository.recordings.value = emptyList()
        after(0)
        assertEquals(1, saved().size, "A video is still to be saved")
        repository.unlistedTrips = emptySet()
        repository.recordings.value = listOf(clip("c", 0, tripId = 500))
        after(0)
        assertEquals(emptyList(), saved())
        assertEquals(emptyMap(), store.files)
    }
}
