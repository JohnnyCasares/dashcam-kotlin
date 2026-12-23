package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.presentation.gallery.GalleryViewModel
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
    private val first = Recording("first", createdAtEpochMs = 1, durationMs = 10, sizeBytes = 100)
    private val second = Recording("second", createdAtEpochMs = 2, durationMs = null, sizeBytes = 200)
    private val session = MutableStateFlow(SessionState())
    private val repository = FakeRecordingRepository().apply { stored = listOf(second, first) }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun galleryTest(block: suspend TestScope.(GalleryViewModel) -> Unit) = runTest {
        block(GalleryViewModel(repository, session))
    }

    @Test
    fun showsRecordingsOnceRefreshed() = galleryTest { viewModel ->
        assertNull(viewModel.uiState.value.recordings)
        viewModel.refresh()
        assertEquals(listOf(second, first), viewModel.uiState.value.recordings)
    }

    @Test
    fun reportsUnavailableStorageUntilItReturns() = galleryTest { viewModel ->
        repository.refreshError = IllegalStateException("no storage")
        viewModel.refresh()
        assertTrue(viewModel.uiState.value.storageUnavailable)
        repository.refreshError = null
        viewModel.refresh()
        assertFalse(viewModel.uiState.value.storageUnavailable)
        assertEquals(2, viewModel.uiState.value.recordings?.size)
    }

    @Test
    fun openGalleryRetriesAVideoThatCouldNotBeSaved() = galleryTest { viewModel ->
        viewModel.refresh()
        val late = Recording("late", createdAtEpochMs = 3, durationMs = 10, sizeBytes = 100)
        repository.stored = listOf(late, second, first)
        session.value = SessionState(notice = Notice.SavedLater("late", StopReason.User))
        assertEquals(listOf(late, second, first), viewModel.uiState.value.recordings)
    }

    @Test
    fun missingVideoIsShownUntilItIsSaved() = galleryTest { viewModel ->
        viewModel.refresh()
        assertFalse(viewModel.uiState.value.lastVideoMissing)
        session.value = SessionState(notice = Notice.SavedLater("late", StopReason.User))
        assertTrue(viewModel.uiState.value.lastVideoMissing)
        session.value = SessionState(notice = Notice.Saved(StopReason.User))
        assertFalse(viewModel.uiState.value.lastVideoMissing)
    }

    @Test
    fun deleteNeedsConfirmation() = galleryTest { viewModel ->
        viewModel.refresh()
        viewModel.askToDelete(first)
        assertEquals(first, viewModel.uiState.value.awaitingDeleteConfirmation)
        assertEquals(emptyList(), repository.deleted)

        viewModel.confirmDelete()
        assertNull(viewModel.uiState.value.awaitingDeleteConfirmation)
        assertEquals(listOf("first"), repository.deleted)
        assertEquals(listOf(second), viewModel.uiState.value.recordings)
        assertFalse(viewModel.uiState.value.deleteFailed)

        viewModel.confirmDelete()
        assertEquals(listOf("first"), repository.deleted)
    }

    @Test
    fun cancelKeepsTheVideo() = galleryTest { viewModel ->
        viewModel.refresh()
        viewModel.askToDelete(first)
        viewModel.cancelDelete()
        viewModel.confirmDelete()
        assertNull(viewModel.uiState.value.awaitingDeleteConfirmation)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun failedDeleteIsReportedUntilDismissed() = galleryTest { viewModel ->
        repository.deleteSucceeds = false
        viewModel.refresh()
        viewModel.askToDelete(first)
        viewModel.confirmDelete()
        assertTrue(viewModel.uiState.value.deleteFailed)
        assertEquals(2, viewModel.uiState.value.recordings?.size)
        viewModel.dismissDeleteError()
        assertFalse(viewModel.uiState.value.deleteFailed)
    }
}
