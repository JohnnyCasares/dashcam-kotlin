package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.presentation.gallery.GalleryViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
    private val repository = FakeRecordingRepository().apply { stored = listOf(second, first) }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun galleryTest(block: suspend TestScope.(GalleryViewModel) -> Unit) = runTest {
        block(GalleryViewModel(repository))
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
