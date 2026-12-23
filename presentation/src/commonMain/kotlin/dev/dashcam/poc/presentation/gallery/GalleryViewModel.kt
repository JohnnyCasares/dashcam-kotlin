package dev.dashcam.poc.presentation.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GalleryUiState(
    /** Null while loading. */
    val recordings: List<Recording>? = null,
    val storageUnavailable: Boolean = false,
    val awaitingDeleteConfirmation: Recording? = null,
    val deleteFailed: Boolean = false,
    /** The last recording could not be added to the list yet; a refresh tries again. */
    val lastVideoMissing: Boolean = false,
)

class GalleryViewModel(
    private val repository: RecordingRepository,
    session: StateFlow<SessionState>,
) : ViewModel() {

    private val screenState = MutableStateFlow(GalleryUiState())

    val uiState: StateFlow<GalleryUiState> =
        combine(repository.recordings, screenState) { recordings, state -> state.copy(recordings = recordings) }
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                GalleryUiState(recordings = repository.recordings.value),
            )

    init {
        viewModelScope.launch {
            session.map { it.notice is Notice.SavedLater }.distinctUntilChanged().collect { isMissing ->
                screenState.update { it.copy(lastVideoMissing = isMissing) }
                // The gallery may be open already, so nobody would open it to try again.
                if (isMissing) refresh()
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val failed = try {
                repository.refresh()
                false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                true
            }
            screenState.update { it.copy(storageUnavailable = failed) }
        }
    }

    suspend fun thumbnail(recordingId: String): ByteArray? = repository.thumbnail(recordingId)

    fun askToDelete(recording: Recording) {
        screenState.update { it.copy(awaitingDeleteConfirmation = recording, deleteFailed = false) }
    }

    fun cancelDelete() {
        screenState.update { it.copy(awaitingDeleteConfirmation = null) }
    }

    fun confirmDelete() {
        val recording = screenState.value.awaitingDeleteConfirmation ?: return
        cancelDelete()
        viewModelScope.launch {
            val deleted = repository.delete(recording.id)
            screenState.update { it.copy(deleteFailed = !deleted) }
        }
    }

    fun dismissDeleteError() {
        screenState.update { it.copy(deleteFailed = false) }
    }
}
