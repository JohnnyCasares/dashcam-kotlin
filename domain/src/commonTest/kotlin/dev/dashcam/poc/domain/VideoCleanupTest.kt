package dev.dashcam.poc.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class VideoCleanupTest {
    private val repository = FakeRecordingRepository()
    private val settings = FakeSettingsRepository()
    private val store = FakeCleanupStore()
    private var now = Instant.parse("2026-12-23T12:00:00Z")
    private val week = RetentionPeriod(1, RetentionUnit.Weeks)

    private val needed = MutableStateFlow<Set<String>?>(emptySet())

    private fun TestScope.cleanup() = VideoCleanup(
        repository,
        settings,
        store,
        backgroundScope,
        object : Clock {
            override fun now() = this@VideoCleanupTest.now
        },
        { TimeZone.UTC },
        needed,
    )

    private fun clip(id: String, age: Duration) = recording(id, (now - age).toEpochMilliseconds())

    private fun videos(vararg clips: Recording) {
        repository.recordings.value = clips.toList()
    }

    private fun setUp(period: RetentionPeriod? = week, lastRun: Duration? = 1.days) {
        settings.settings.value = AppSettings(deleteAfter = period)
        store.lastAgeCheck = lastRun?.let { now - it }
        videos(clip("new", 1.days), clip("old", 8.days), clip("older", 20.days))
    }

    @Test
    fun deletesOnlyWhatIsOldAndRemembersTheTime() = runTest {
        setUp()
        cleanup().runByAge()
        assertEquals(listOf("older", "old"), repository.deleted)
        assertEquals(now, store.lastAgeCheck)
    }

    @Test
    fun neverIsTheDefaultAndDeletesNothing() = runTest {
        assertNull(AppSettings().deleteAfter)
        setUp(period = null)
        val cleanup = cleanup()
        cleanup.runByAge()
        cleanup.setAppVisible(true)
        runCurrent()
        assertEquals(emptyList(), repository.deleted)
        assertNull(cleanup.state.value.ageQuestion)
    }

    @Test
    fun whatIsStillNeededDoesNotGoForItsAge() = runTest {
        setUp()
        needed.value = setOf("older")
        val cleanup = cleanup()
        assertEquals(listOf("old"), cleanup.findExpired(week).ids)
        cleanup.runByAge()
        assertEquals(listOf("old"), repository.deleted)
        needed.value = emptySet()
        cleanup.runByAge()
        assertEquals(listOf("old", "older"), repository.deleted)
    }

    @Test
    fun nothingGoesForItsAgeUntilItIsKnownWhatIsNeeded() = runTest {
        setUp()
        needed.value = null
        val cleanup = cleanup()
        cleanup.runByAge()
        cleanup.setAppVisible(true)
        runCurrent()
        assertEquals(emptyList(), repository.deleted)
        needed.value = setOf("old")
        runCurrent()
        assertEquals(listOf("older"), repository.deleted)
    }

    @Test
    fun aPeriodCanBeSetBeforeItIsKnownWhatIsNeeded() = runTest {
        setUp(period = null)
        needed.value = null
        val cleanup = cleanup()
        // The user sees everything it could be, and nothing goes yet.
        val shown = cleanup.findExpired(week)
        assertEquals(listOf("older", "old"), shown.ids)
        assertEquals(0, cleanup.changePeriod(week, shown))
        assertEquals(week, settings.settings.value.deleteAfter)
        assertEquals(emptyList(), repository.deleted)
        needed.value = setOf("old")
        cleanup.runByAge()
        assertEquals(listOf("older"), repository.deleted)
    }

    @Test
    fun recordingGetsRoomEvenIfNothingIsKnownAboutWhatIsNeeded() = runTest {
        setUp()
        needed.value = null
        repository.free = 0
        cleanup().makeRoom(below = 1, until = 1, runningTripId = null, { _, _ -> true }, {})
        assertEquals(listOf("older"), repository.deleted)
    }

    @Test
    fun nothingHappensBeforeTheVideosAreLoaded() = runTest {
        setUp()
        repository.recordings.value = null
        cleanup().runByAge()
        assertEquals(emptyList(), repository.deleted)
        assertEquals(now - 1.days, store.lastAgeCheck)
    }

    @Test
    fun aFailureSkipsOnlyThatVideoAndIsTriedAgain() = runTest {
        setUp()
        repository.undeletable += "older"
        val cleanup = cleanup()
        cleanup.runByAge()
        assertEquals(listOf("old"), repository.deleted)
        repository.undeletable.clear()
        cleanup.runByAge()
        assertEquals(listOf("old", "older"), repository.deleted)
    }

    @Test
    fun aClockSetBackDeletesNothingAndIsRemembered() = runTest {
        setUp(lastRun = (-60).days)
        val cleanup = cleanup()
        cleanup.runByAge()
        assertEquals(emptyList(), repository.deleted)
        assertEquals(now, store.lastAgeCheck)
        // Back to the right time: a big step again, so the user is asked.
        now += 60.days
        cleanup.runByAge()
        assertEquals(emptyList(), repository.deleted)
        assertEquals(3, cleanup.state.value.ageQuestion?.ids?.size)
    }

    @Test
    fun afterABigStepNothingIsDeletedUntilConfirmed() = runTest {
        setUp(lastRun = 8.days)
        val cleanup = cleanup()
        cleanup.runByAge()
        cleanup.runByAge()
        assertEquals(ExpiredVideos(week, listOf("older", "old"), 2_000), cleanup.state.value.ageQuestion)
        assertEquals(emptyList(), repository.deleted)
        assertEquals(now - 8.days, store.lastAgeCheck)

        val shown = cleanup.state.value.ageQuestion!!
        cleanup.confirmAge(shown)
        cleanup.confirmAge(shown)
        assertNull(cleanup.state.value.ageQuestion)
        runCurrent()
        assertEquals(listOf("older", "old"), repository.deleted)
        assertEquals(now, store.lastAgeCheck)
    }

    @Test
    fun aQuestionFromAWrongClockIsWithdrawn() = runTest {
        setUp(lastRun = 1.days)
        val cleanup = cleanup()
        now += 60.days
        cleanup.runByAge()
        assertEquals(3, cleanup.state.value.ageQuestion?.ids?.size)
        now -= 62.days
        cleanup.runByAge()
        assertNull(cleanup.state.value.ageQuestion)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun anUnknownLastRunAsks() = runTest {
        setUp(lastRun = null)
        val cleanup = cleanup()
        cleanup.runByAge()
        assertEquals(emptyList(), repository.deleted)
        assertEquals(2, cleanup.state.value.ageQuestion?.ids?.size)
    }

    @Test
    fun notNowCountsUntilTheNextLaunch() = runTest {
        setUp(lastRun = 8.days)
        val cleanup = cleanup()
        cleanup.runByAge()
        cleanup.postponeAge()
        cleanup.runByAge()
        runCurrent()
        assertNull(cleanup.state.value.ageQuestion)
        assertEquals(emptyList(), repository.deleted)
        assertEquals(now - 8.days, store.lastAgeCheck)

        val nextLaunch = cleanup()
        nextLaunch.runByAge()
        assertEquals(2, nextLaunch.state.value.ageQuestion?.ids?.size)
    }

    @Test
    fun confirmingDeletesOnlyWhatWasAskedAboutAndIsStillNotNeeded() = runTest {
        setUp(lastRun = 8.days)
        val cleanup = cleanup()
        cleanup.runByAge()
        val shown = cleanup.state.value.ageQuestion!!
        videos(clip("new", 1.days), clip("old", 8.days).copy(isKept = true), clip("older", 20.days), clip("other", 30.days))
        cleanup.confirmAge(shown)
        runCurrent()
        assertEquals(listOf("older"), repository.deleted)
    }

    @Test
    fun changingThePeriodWithdrawsTheQuestion() = runTest {
        setUp(lastRun = 8.days)
        val cleanup = cleanup()
        cleanup.runByAge()
        val shown = cleanup.state.value.ageQuestion!!
        cleanup.changePeriod(null)
        assertNull(cleanup.state.value.ageQuestion)
        cleanup.confirmAge(shown)
        runCurrent()
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun turningItOffStopsARunningCleanUp() = changeDuringCleanUp(to = null)

    @Test
    fun aLongerPeriodStopsARunningCleanUp() = changeDuringCleanUp(to = RetentionPeriod(2, RetentionUnit.Months))

    private fun changeDuringCleanUp(to: RetentionPeriod?) = runTest {
        setUp()
        val gate = CompletableDeferred<Unit>()
        repository.deleteGate = gate
        val cleanup = cleanup()
        backgroundScope.launch { cleanup.runByAge() }
        runCurrent()
        backgroundScope.launch { cleanup.changePeriod(to) }
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("older"), repository.deleted)
        assertEquals(to, settings.settings.value.deleteAfter)
    }

    @Test
    fun confirmingAfterTheClockWasCorrectedDeletesNothing() = runTest {
        setUp()
        videos(clip("yesterday", 1.days), clip("today", 1.hours))
        val cleanup = cleanup()
        now += 60.days
        cleanup.runByAge()
        val shown = cleanup.state.value.ageQuestion!!
        assertEquals(2, shown.ids.size)
        now -= 60.days
        cleanup.confirmAge(shown)
        runCurrent()
        assertEquals(emptyList(), repository.deleted)
        assertNull(cleanup.state.value.ageQuestion)
    }

    @Test
    fun agreeingAfterTheClockWasCorrectedDeletesNothing() = runTest {
        setUp(period = null)
        videos(clip("yesterday", 1.days))
        val cleanup = cleanup()
        now += 60.days
        val agreed = cleanup.findExpired(week)
        assertEquals(listOf("yesterday"), agreed.ids)
        now -= 60.days
        assertEquals(0, cleanup.changePeriod(week, agreed))
        assertEquals(emptyList(), repository.deleted)
        assertEquals(week, settings.settings.value.deleteAfter)
    }

    @Test
    fun anOpenPlayerDoesNotUseUpTheCheckOfTheClock() = runTest {
        setUp(lastRun = 8.days)
        videos(clip("old", 9.days))
        val cleanup = cleanup()
        cleanup.setInUse(VideoHolder.Player, setOf("old"))
        cleanup.runByAge()
        assertNull(cleanup.state.value.ageQuestion)
        assertEquals(now - 8.days, store.lastAgeCheck)

        cleanup.setInUse(VideoHolder.Player, emptySet())
        cleanup.runByAge()
        assertEquals(listOf("old"), cleanup.state.value.ageQuestion?.ids)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun videosInUseStay() = runTest {
        setUp()
        val cleanup = cleanup()
        cleanup.setInUse(VideoHolder.Player, setOf("old", "older"))
        cleanup.setInUse(VideoHolder.Player, setOf("older"))
        cleanup.runByAge()
        assertEquals(listOf("old"), repository.deleted)
        cleanup.setInUse(VideoHolder.Player, emptySet())
        cleanup.runByAge()
        assertEquals(listOf("old", "older"), repository.deleted)
    }

    @Test
    fun aVideoOpenedDuringTheCleanUpStays() = runTest {
        setUp()
        val gate = CompletableDeferred<Unit>()
        repository.deleteGate = gate
        val cleanup = cleanup()
        backgroundScope.launch { cleanup.runByAge() }
        runCurrent()
        cleanup.setInUse(VideoHolder.Player, setOf("old"))
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("older"), repository.deleted)
    }

    // Choosing a period

    @Test
    fun choosingAPeriodDeletesNothingWithoutAgreement() = runTest {
        setUp(period = null, lastRun = null)
        val cleanup = cleanup()
        val expired = cleanup.findExpired(week)
        assertEquals(ExpiredVideos(week, listOf("older", "old"), 2_000), expired)
        assertEquals(emptyList(), repository.deleted)
        assertNull(settings.settings.value.deleteAfter)
        assertNull(store.lastAgeCheck)

        repository.undeletable += "old"
        assertEquals(1, cleanup.changePeriod(week, expired))
        assertEquals(week, settings.settings.value.deleteAfter)
        assertEquals(now, store.lastAgeCheck)
        assertEquals(listOf("older"), repository.deleted)
    }

    @Test
    fun aVideoSomebodyKeptOrDeletedFirstIsNoFailure() = runTest {
        setUp(period = null)
        val cleanup = cleanup()
        val expired = cleanup.findExpired(week)
        videos(clip("new", 1.days), clip("old", 8.days).copy(isKept = true))
        assertEquals(0, cleanup.changePeriod(week, expired))
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun unavailableStorageIsReportedWhenChoosingAPeriod() = runTest {
        assertFailsWith<IllegalStateException> { cleanup().findExpired(week) }
    }

    @Test
    fun agreementForAnotherPeriodIsRefused() = runTest {
        setUp(period = null)
        val cleanup = cleanup()
        val expired = cleanup.findExpired(week)
        assertFailsWith<IllegalArgumentException> { cleanup.changePeriod(RetentionPeriod(2, RetentionUnit.Weeks), expired) }
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun oldClipsAreRecognisedEvenIfKept() = runTest {
        setUp()
        val cleanup = cleanup()
        assertEquals(week, cleanup.periodPassedBy(clip("a", 8.days).copy(isKept = true)))
        assertNull(cleanup.periodPassedBy(clip("a", 6.days).copy(isKept = true)))
        settings.settings.value = AppSettings()
        assertNull(cleanup.periodPassedBy(clip("a", 8.days)))
    }

    // Space

    private fun fourVideos(free: Long) {
        videos(clip("d", 1.days), clip("c", 2.days), clip("b", 3.days), clip("a", 4.days))
        repository.free = free
    }

    /** Returns how many videos were deleted. */
    private suspend fun VideoCleanup.makeRoom(
        until: Long,
        below: Long = until,
        isWorthIt: (Long, Long) -> Boolean = { _, _ -> true },
    ): Int {
        var deleted = 0
        makeRoom(below, until, runningTripId = null, isWorthIt) { deleted++ }
        return deleted
    }

    @Test
    fun deletesNoMoreThanIsMissing() = runTest {
        fourVideos(free = 1_000)
        assertEquals(2, cleanup().makeRoom(3_000))
        assertEquals(listOf("a", "b"), repository.deleted)
        assertEquals(0, cleanup().makeRoom(3_000))
        assertEquals(1, cleanup().makeRoom(3_001))
        assertEquals(listOf("a", "b", "c"), repository.deleted)
    }

    @Test
    fun spaceThatIsReportedLateDoesNotCostMoreVideos() = runTest {
        fourVideos(free = 1_000)
        repository.deletingFreesSpace = false
        assertEquals(2, cleanup().makeRoom(3_000))
    }

    @Test
    fun aVideoThatCannotBeDeletedIsReplacedByTheNext() = runTest {
        fourVideos(free = 0)
        repository.undeletable += "a"
        assertEquals(2, cleanup().makeRoom(2_000))
        assertEquals(listOf("b", "c"), repository.deleted)
    }

    @Test
    fun keptVideosAndVideosInUseNeverGoForSpace() = runTest {
        fourVideos(free = 0)
        repository.recordings.value = repository.recordings.value?.map { it.copy(isKept = it.id == "a") }
        val cleanup = cleanup()
        cleanup.setInUse(VideoHolder.Player, setOf("b"))
        assertEquals(SpaceObstacle.TooLittleToGain, cleanup.spaceObstacle())
        assertEquals(2, cleanup.makeRoom(1_000_000))
        assertEquals(listOf("c", "d"), repository.deleted)
        assertNull(cleanup.spaceObstacle())
        cleanup.setInUse(VideoHolder.Player, emptySet())
        cleanup.makeRoom(1_000_000)
        assertEquals(SpaceObstacle.OnlyKeptLeft, cleanup.spaceObstacle())
        assertEquals(0, cleanup.makeRoom(1_000_000))
    }

    @Test
    fun enoughSpaceCostsNothing() = runTest {
        fourVideos(free = 1_000)
        assertEquals(0, cleanup().makeRoom(until = 3_000, below = 1_000))
        assertEquals(2, cleanup().makeRoom(until = 3_000, below = 1_001))
    }

    @Test
    fun nothingIsDeletedIfItIsNotWorthIt() = runTest {
        fourVideos(free = 700)
        repository.recordings.value = repository.recordings.value?.map { it.copy(isKept = it.id == "a") }
        val cleanup = cleanup()
        cleanup.setInUse(VideoHolder.Player, setOf("b"))
        val asked = mutableListOf<Pair<Long, Long>>()
        val deleted = cleanup.makeRoom(1_000_000) { free, deletable ->
            asked += free to deletable
            false
        }
        assertEquals(0, deleted)
        assertEquals(listOf(700L to 2_000L), asked)
        assertEquals(SpaceObstacle.TooLittleToGain, cleanup.spaceObstacle())
    }

    @Test
    fun aFailureIsNoLongerCountedAsGain() = runTest {
        fourVideos(free = 700)
        repository.undeletable += "b"
        val asked = mutableListOf<Pair<Long, Long>>()
        val deleted = cleanup().makeRoom(1_000_000) { free, deletable ->
            asked += free to deletable
            deletable > 3_000
        }
        // The deleted one still counts, because its space was gained.
        assertEquals(listOf(700L to 4_000L, 700L to 3_000L), asked)
        assertEquals(1, deleted)
        assertEquals(listOf("a"), repository.deleted)
    }

    @Test
    fun cancellingStillCountsTheVideoThatIsBeingDeleted() = runTest {
        fourVideos(free = 0)
        val gate = CompletableDeferred<Unit>()
        repository.deleteGate = gate
        var deleted = 0
        val job = backgroundScope.launch { cleanup().makeRoom(1_000_000, 1_000_000, null, { _, _ -> true }) { deleted++ } }
        runCurrent()
        job.cancel()
        runCurrent()
        assertFalse(job.isCompleted)
        gate.complete(Unit)
        runCurrent()
        assertTrue(job.isCompleted)
        assertEquals(listOf("a"), repository.deleted)
        assertEquals(1, deleted)
    }

    @Test
    fun choosingToStopEndsMakingRoomAtOnce() = runTest {
        fourVideos(free = 0)
        val gate = CompletableDeferred<Unit>()
        repository.deleteGate = gate
        val cleanup = cleanup()
        backgroundScope.launch { cleanup.makeRoom(1_000_000) }
        runCurrent()
        cleanup.setWhenFull(WhenFull.StopRecording)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("a"), repository.deleted)
        assertEquals(0, cleanup.makeRoom(1_000_000))
        assertNull(cleanup.spaceObstacle())
    }

    @Test
    fun ageAndSpaceNeverDeleteAtTheSameTime() = runTest {
        setUp()
        repository.free = 0
        repository.deletingFreesSpace = false
        val gate = CompletableDeferred<Unit>()
        repository.deleteGate = gate
        val cleanup = cleanup()
        backgroundScope.launch { cleanup.runByAge() }
        backgroundScope.launch { cleanup.makeRoom(1) }
        runCurrent()
        assertEquals(listOf("older"), repository.deleted)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("older", "old", "new"), repository.deleted)
    }

    // The news about making room

    @Test
    fun nothingGoesForSpaceUntilTheNewsIsAnswered() = runTest {
        fourVideos(free = 0)
        store.spaceNews = SpaceNews.Undecided
        val cleanup = cleanup()
        assertEquals(0, cleanup.makeRoom(1_000))
        cleanup.setAppVisible(true)
        runCurrent()
        assertTrue(cleanup.state.value.hasSpaceNews)
        assertEquals(0, cleanup.makeRoom(1_000))

        val nextLaunch = cleanup()
        assertEquals(0, nextLaunch.makeRoom(1_000))
        nextLaunch.setAppVisible(true)
        runCurrent()
        assertTrue(nextLaunch.state.value.hasSpaceNews)
        nextLaunch.confirmSpaceNews()
        assertFalse(nextLaunch.state.value.hasSpaceNews)
        assertEquals(1, nextLaunch.makeRoom(1_000))
    }

    @Test
    fun whenHalfOfTheSpaceIsKeptTheUserIsToldOnce() = runTest {
        fun space(kept: Long, other: Long, free: Long) {
            repository.free = free
            videos(clip("kept", 1.days).copy(sizeBytes = kept, isKept = true), clip("other", 2.days).copy(sizeBytes = other))
        }
        space(kept = 49, other = 11, free = 40)
        val cleanup = cleanup()
        cleanup.setAppVisible(true)
        runCurrent()
        assertFalse(cleanup.state.value.tellsHalfIsKept)
        space(kept = 50, other = 10, free = 40)
        runCurrent()
        assertTrue(cleanup.state.value.tellsHalfIsKept)

        val nextLaunch = cleanup()
        nextLaunch.setAppVisible(true)
        runCurrent()
        assertTrue(nextLaunch.state.value.tellsHalfIsKept, "Until it is read")
        nextLaunch.confirmHalfIsKept()
        assertFalse(nextLaunch.state.value.tellsHalfIsKept)
        space(kept = 60, other = 0, free = 40)
        runCurrent()
        assertFalse(nextLaunch.state.value.tellsHalfIsKept, "Known already")

        space(kept = 10, other = 50, free = 40)
        runCurrent()
        space(kept = 55, other = 5, free = 40)
        runCurrent()
        assertTrue(nextLaunch.state.value.tellsHalfIsKept, "It had been solved in between")
    }

    @Test
    fun withoutVideosThereIsNoNews() = runTest {
        videos()
        store.spaceNews = SpaceNews.Undecided
        val cleanup = cleanup()
        cleanup.setAppVisible(true)
        runCurrent()
        assertFalse(cleanup.state.value.hasSpaceNews)
        assertEquals(SpaceNews.Answered, store.spaceNews)
    }

    @Test
    fun choosingWhatHappensAnswersTheNews() = runTest {
        fourVideos(free = 0)
        store.spaceNews = SpaceNews.Unanswered
        val cleanup = cleanup()
        cleanup.setAppVisible(true)
        runCurrent()
        cleanup.setWhenFull(WhenFull.DeleteOldest)
        assertFalse(cleanup.state.value.hasSpaceNews)
        assertEquals(1, cleanup.makeRoom(1_000))
    }

    @Test
    fun theNewsAndTheAgeQuestionDoNotReplaceEachOther() = runTest {
        setUp(lastRun = 8.days)
        store.spaceNews = SpaceNews.Undecided
        val cleanup = cleanup()
        cleanup.setAppVisible(true)
        runCurrent()
        assertTrue(cleanup.state.value.hasSpaceNews)
        assertEquals(2, cleanup.state.value.ageQuestion?.ids?.size)
        cleanup.confirmSpaceNews()
        assertEquals(2, cleanup.state.value.ageQuestion?.ids?.size)
        assertEquals(emptyList(), repository.deleted)
    }

    // Visibility

    @Test
    fun merelyExistingDeletesNothing() = runTest {
        setUp()
        cleanup()
        runCurrent()
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun runsOnceVisibleAndLoadedAndThenAfterMoreThanAnHour() = runTest {
        setUp()
        val loaded = repository.recordings.value
        repository.recordings.value = null
        val cleanup = cleanup()
        cleanup.setAppVisible(true)
        runCurrent()
        assertEquals(emptyList(), repository.deleted)
        repository.recordings.value = loaded
        runCurrent()
        assertEquals(listOf("older", "old"), repository.deleted)

        videos(clip("third", 10.days))
        now += 59.minutes
        cleanup.setAppVisible(false)
        cleanup.setAppVisible(true)
        runCurrent()
        assertEquals(2, repository.deleted.size)
        now += 2.hours
        cleanup.setAppVisible(true)
        runCurrent()
        assertEquals(listOf("older", "old", "third"), repository.deleted)
    }

    @Test
    fun leavingTheAppBeforeTheVideosAreLoadedDeletesNothing() = runTest {
        setUp()
        val loaded = repository.recordings.value
        repository.recordings.value = null
        val cleanup = cleanup()
        cleanup.setAppVisible(true)
        runCurrent()
        cleanup.setAppVisible(false)
        repository.recordings.value = loaded
        runCurrent()
        assertEquals(emptyList(), repository.deleted)
    }
}
