package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.LateCommit
import dev.dashcam.poc.domain.Moment
import dev.dashcam.poc.domain.MomentCause
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RetentionPeriod
import dev.dashcam.poc.domain.RetentionUnit
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.domain.Trip
import dev.dashcam.poc.domain.tripsOf
import dev.dashcam.poc.presentation.gallery.DeleteRequest
import dev.dashcam.poc.presentation.gallery.GalleryViewModel
import dev.dashcam.poc.presentation.gallery.ReleaseRequest
import dev.dashcam.poc.presentation.gallery.whyNotPlayable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class GalleryViewModelTest {
    private val first = recording("first", createdAtEpochMs = 1, durationMs = 10, sizeBytes = 100)
    private val second = recording("second", createdAtEpochMs = 2, durationMs = null, sizeBytes = 200)
    private val settings = FakeSettingsRepository()
    private val loggedTrips = MutableStateFlow<Set<Long>?>(null)
    private val phoneLoggedTrips = MutableStateFlow<Set<Long>?>(null)
    private val impactTestedTrips = MutableStateFlow<Set<Long>?>(null)
    private val moments = MutableStateFlow(emptyMap<Long, List<Moment>>())
    private val reported = mutableListOf<Recording>()
    private val session = MutableStateFlow(SessionState())
    private val repository = FakeRecordingRepository().apply { stored = listOf(second, first) }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun galleryTest(block: suspend TestScope.(GalleryViewModel) -> Unit) = runTest {
        block(GalleryViewModel(repository, videoCleanup(repository, settings, backgroundScope), session, loggedTrips, phoneLoggedTrips, impactTestedTrips, moments, reported::add))
    }

    private fun GalleryViewModel.clips() = uiState.value.trips?.flatMap { it.clips }

    private val tripClips = listOf(
        recording("a", createdAtEpochMs = 100, durationMs = 20, sizeBytes = 1, tripId = 100),
        recording("b", createdAtEpochMs = 120, durationMs = null, sizeBytes = 2, tripId = 100, isKept = true),
        recording("c", createdAtEpochMs = 140, durationMs = 5, sizeBytes = 4, tripId = 100),
    )

    @Test
    fun clipsAreGroupedByTrip() = galleryTest { viewModel ->
        repository.stored = listOf(first) + tripClips.reversed()
        viewModel.refresh()
        val trips = checkNotNull(viewModel.uiState.value.trips)
        assertEquals(listOf(100L, 1L), trips.map { it.id })
        assertEquals(tripClips, trips.first().clips)
        assertEquals(25L, trips.first().durationMs)
        assertEquals(7L, trips.first().sizeBytes)
        assertNull(tripsOf(listOf(second)).single().durationMs)
        assertEquals(tripClips[2], Trip(100, tripClips.drop(1)).cover)
        assertEquals(second, Trip(2, listOf(second)).cover)
    }

    @Test
    fun aTripHasItsSavedMoments() = galleryTest { viewModel ->
        val moment = Moment(tripId = 100, timeMs = 130, MomentCause.Button)
        moments.value = mapOf(100L to listOf(moment))
        assertEquals(mapOf(100L to listOf(moment)), viewModel.uiState.value.moments)
        assertEquals(listOf(true, false), listOf(100L, 1L).map(viewModel.uiState.value::hasDetails))
    }

    @Test
    fun aMomentSaysThatItsVideosAreDeletedOnlyIfThatIsSo() = galleryTest { viewModel ->
        val moment = Moment(tripId = 100, timeMs = 130, MomentCause.Button)
        val damaged = tripClips[1].copy(tripId = 100, createdAtEpochMs = 100, durationMs = null)
        fun reason(clips: List<Recording>, isRunning: Boolean = false) =
            whyNotPlayable(moment, clips, isRunning, viewModel.uiState.value.hasUnsavedVideos)
        assertEquals(Strings.MOMENT_GONE, reason(emptyList()))
        assertEquals(Strings.MOMENT_NOT_PLAYABLE, reason(listOf(damaged)))
        assertEquals(Strings.MOMENT_NOT_READY, reason(emptyList(), isRunning = true))
        repository.lateCommits.value = mapOf("a" to LateCommit.Saved, "b" to LateCommit.Waiting)
        assertEquals(Strings.MOMENT_NOT_PLAYABLE, reason(emptyList()))
        repository.lateCommits.value = mapOf("a" to LateCommit.Saved, "b" to LateCommit.Dropped)
        assertEquals(Strings.MOMENT_GONE, reason(emptyList()))
    }

    @Test
    fun playlistStartsAtTheChosenClipAndSkipsDamagedOnes() = galleryTest { viewModel ->
        repository.stored = tripClips + first
        viewModel.refresh()
        val state = viewModel.uiState.value
        assertEquals(listOf("a", "c"), state.playlistFrom("a"))
        assertEquals(listOf("c"), state.playlistFrom("c"))
        assertEquals(listOf("first"), state.playlistFrom("first"))
        assertEquals(emptyList(), state.playlistFrom("gone"))
        assertEquals(tripClips[1], state.clip("b"))
    }

    @Test
    fun deletingATripLeavesKeptClipsAndLaterOnes() = galleryTest { viewModel ->
        repository.stored = tripClips
        viewModel.refresh()
        viewModel.askToDelete(viewModel.uiState.value.trips!!.single())
        assertEquals(
            DeleteRequest.WholeTrip(listOf(tripClips[0], tripClips[2]), keptCount = 1),
            viewModel.uiState.value.deleteRequest,
        )
        val later = recording("d", createdAtEpochMs = 160, tripId = 100)
        repository.stored = tripClips + later
        viewModel.refresh()
        // Kept while the question was open.
        repository.setKept("c", true)
        viewModel.confirmDelete()
        assertEquals(listOf("b", "c", "d"), viewModel.clips()?.map { it.id })
        assertEquals(0, viewModel.uiState.value.failedDeletions)
    }

    @Test
    fun onlyWhatWasReallyDeletedIsReported() = galleryTest { viewModel ->
        repository.stored = tripClips
        repository.undeletable += "a"
        viewModel.refresh()
        viewModel.askToDelete(viewModel.uiState.value.trips!!.single())
        assertEquals(emptyList(), reported)
        viewModel.confirmDelete()
        assertEquals(listOf("c"), reported.map { it.id })
    }

    @Test
    fun failedTripDeletionsAreCounted() = galleryTest { viewModel ->
        repository.stored = tripClips
        repository.undeletable += setOf("a", "c")
        viewModel.refresh()
        viewModel.askToDelete(viewModel.uiState.value.trips!!.single())
        viewModel.confirmDelete()
        assertEquals(2, viewModel.uiState.value.failedDeletions)
        assertEquals("Couldn't delete 2 clips.", Strings.deletionsFailed(2))
    }

    @Test
    fun aTripOfKeptClipsHasNothingToDelete() = galleryTest { viewModel ->
        viewModel.askToDelete(Trip(100, tripClips.map { it.copy(isKept = true) }))
        assertNull(viewModel.uiState.value.deleteRequest)
    }

    @Test
    fun clipCanBeKeptAndReleased() = galleryTest { viewModel ->
        viewModel.refresh()
        viewModel.setKept(first, true)
        assertEquals(true, viewModel.uiState.value.clip("first")?.isKept)
        viewModel.setKept(first, false)
        assertEquals(false, viewModel.uiState.value.clip("first")?.isKept)
        assertFalse(viewModel.uiState.value.keepFailed)

        repository.setKeptSucceeds = false
        viewModel.setKept(first, true)
        assertTrue(viewModel.uiState.value.keepFailed)
        viewModel.dismissKeepError()
        assertFalse(viewModel.uiState.value.keepFailed)
    }

    @Test
    fun releasingAnOldClipAsksFirst() = galleryTest { viewModel ->
        val week = RetentionPeriod(1, RetentionUnit.Weeks)
        settings.settings.value = AppSettings(deleteAfter = week)
        val old = first.copy(isKept = true)
        repository.stored = listOf(old)
        viewModel.refresh()
        viewModel.setKept(old, false)
        assertEquals(ReleaseRequest(old, week), viewModel.uiState.value.releaseRequest)
        viewModel.cancelRelease()
        viewModel.confirmRelease()
        assertEquals(true, viewModel.uiState.value.clip("first")?.isKept)

        viewModel.setKept(old, false)
        viewModel.confirmRelease()
        assertEquals(false, viewModel.uiState.value.clip("first")?.isKept)
        assertNull(viewModel.uiState.value.releaseRequest)
        assertEquals("This clip is older than 1 week and will be deleted soon.", Strings.releaseDetails(week))
    }

    @Test
    fun tripDeletionTexts() {
        assertEquals("8 clips will be deleted. 2 kept clips stay.", Strings.deleteTripDetails(8, 2))
        assertEquals("1 clip will be deleted. 1 kept clip stays.", Strings.deleteTripDetails(1, 1))
        assertEquals("3 clips will be deleted.", Strings.deleteTripDetails(3, 0))
    }

    @Test
    fun runningTripIsMarked() = galleryTest { viewModel ->
        assertNull(viewModel.uiState.value.runningTripId)
        session.value = SessionState(currentTripId = 100)
        assertEquals(100L, viewModel.uiState.value.runningTripId)
    }

    @Test
    fun showsRecordingsOnceRefreshed() = galleryTest { viewModel ->
        assertNull(viewModel.clips())
        viewModel.refresh()
        assertEquals(listOf(second, first), viewModel.clips())
    }

    @Test
    fun reportsUnavailableStorageUntilItReturns() = galleryTest { viewModel ->
        repository.refreshError = IllegalStateException("no storage")
        viewModel.refresh()
        assertTrue(viewModel.uiState.value.storageUnavailable)
        repository.refreshError = null
        viewModel.refresh()
        assertFalse(viewModel.uiState.value.storageUnavailable)
        assertEquals(2, viewModel.uiState.value.trips?.size)
    }

    @Test
    fun openGalleryRetriesAVideoThatCouldNotBeSaved() = galleryTest { viewModel ->
        viewModel.refresh()
        val late = recording("late", createdAtEpochMs = 3, durationMs = 10, sizeBytes = 100)
        repository.stored = listOf(late, second, first)
        session.value = SessionState(notice = Notice.SavedLater(setOf("late"), StopReason.User))
        assertEquals(listOf(late, second, first), viewModel.clips())
    }

    @Test
    fun missingVideoIsShownUntilItIsSaved() = galleryTest { viewModel ->
        viewModel.refresh()
        assertFalse(viewModel.uiState.value.lastVideoMissing)
        session.value = SessionState(notice = Notice.SavedLater(setOf("late"), StopReason.User))
        assertTrue(viewModel.uiState.value.lastVideoMissing)
        session.value = SessionState(notice = Notice.Saved(StopReason.User))
        assertFalse(viewModel.uiState.value.lastVideoMissing)
    }

    @Test
    fun saysWhenTheLogsGoToo() = galleryTest { viewModel ->
        fun deletesLogs() = viewModel.uiState.value.let { it.deletesLogs(it.deleteRequest!!) }
        repository.stored = tripClips
        viewModel.refresh()
        val trip = viewModel.uiState.value.trips!!.single()
        viewModel.askToDelete(trip)
        assertFalse(deletesLogs(), "There is no log")
        loggedTrips.value = setOf(trip.id)
        assertEquals(setOf(trip.id), viewModel.uiState.value.loggedTrips)
        assertFalse(deletesLogs(), "The kept clip stays, and with it the log")
        repository.setKept("b", false)
        viewModel.askToDelete(viewModel.uiState.value.trips!!.single())
        assertTrue(deletesLogs())
        viewModel.askToDelete(tripClips.first())
        assertFalse(deletesLogs())
        session.value = SessionState(currentTripId = trip.id)
        viewModel.askToDelete(viewModel.uiState.value.trips!!.single())
        assertFalse(deletesLogs(), "The trip goes on")
        session.value = SessionState()
        loggedTrips.value = emptySet()
        assertFalse(deletesLogs())
        phoneLoggedTrips.value = setOf(trip.id)
        assertTrue(viewModel.uiState.value.hasLog(trip.id))
        assertTrue(deletesLogs(), "The other kind of log")
        phoneLoggedTrips.value = emptySet()
        assertFalse(deletesLogs())
        impactTestedTrips.value = setOf(trip.id)
        assertTrue(viewModel.uiState.value.hasLog(trip.id))
        assertTrue(deletesLogs(), "The third kind")
    }

    @Test
    fun deleteNeedsConfirmation() = galleryTest { viewModel ->
        viewModel.refresh()
        viewModel.askToDelete(first)
        assertEquals(DeleteRequest.Clip(first), viewModel.uiState.value.deleteRequest)
        assertEquals(emptyList(), repository.deleted)

        viewModel.confirmDelete()
        assertNull(viewModel.uiState.value.deleteRequest)
        assertEquals(listOf("first"), repository.deleted)
        assertEquals(listOf(second), viewModel.clips())
        assertEquals(0, viewModel.uiState.value.failedDeletions)

        viewModel.confirmDelete()
        assertEquals(listOf("first"), repository.deleted)
    }

    @Test
    fun cancelKeepsTheVideo() = galleryTest { viewModel ->
        viewModel.refresh()
        viewModel.askToDelete(first)
        viewModel.cancelDelete()
        viewModel.confirmDelete()
        assertNull(viewModel.uiState.value.deleteRequest)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun aClipThatIsGoneAlreadyIsNoFailure() = galleryTest { viewModel ->
        viewModel.refresh()
        viewModel.askToDelete(first)
        repository.deleteSucceeds = false
        repository.stored = listOf(second)
        viewModel.confirmDelete()
        assertEquals(0, viewModel.uiState.value.failedDeletions)
        assertEquals(listOf(second), viewModel.clips())
    }

    @Test
    fun failedDeleteIsReportedUntilDismissed() = galleryTest { viewModel ->
        repository.deleteSucceeds = false
        viewModel.refresh()
        viewModel.askToDelete(first)
        viewModel.confirmDelete()
        assertEquals(1, viewModel.uiState.value.failedDeletions)
        assertEquals(2, viewModel.uiState.value.trips?.size)
        viewModel.dismissDeleteError()
        assertEquals(0, viewModel.uiState.value.failedDeletions)
    }
}
