package dev.dashcam.poc.presentation.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dashcam.poc.domain.LateCommit
import dev.dashcam.poc.domain.Moment
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.RetentionPeriod
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.Trip
import dev.dashcam.poc.domain.VideoCleanup
import dev.dashcam.poc.domain.VideoHolder
import dev.dashcam.poc.domain.tripsOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the user is asked to confirm. */
sealed interface DeleteRequest {
    data class Clip(val clip: Recording) : DeleteRequest

    /** Exactly the clips the user was told about, even if the trip has grown since. */
    data class WholeTrip(val clips: List<Recording>, val keptCount: Int) : DeleteRequest
}

/** The user wants to release a kept clip that is older than [period], and so would soon be deleted. */
data class ReleaseRequest(val clip: Recording, val period: RetentionPeriod)

data class GalleryUiState(
    /** Null while loading. */
    val trips: List<Trip>? = null,
    /** The trip being recorded; it is listed once it has a finished clip. */
    val runningTripId: Long? = null,
    /** The trips that have a log. */
    val loggedTrips: Set<Long> = emptySet(),
    /** The trips that have a log of battery and heat. */
    val phoneLoggedTrips: Set<Long> = emptySet(),
    /** The trips that have a log of the impact test. */
    val impactTestedTrips: Set<Long> = emptySet(),
    /** The saved moments of each trip, oldest first. */
    val moments: Map<Long, List<Moment>> = emptyMap(),
    /** Some videos could not be saved yet, so they are not in the list. */
    val hasUnsavedVideos: Boolean = false,
    val storageUnavailable: Boolean = false,
    val deleteRequest: DeleteRequest? = null,
    val failedDeletions: Int = 0,
    val keepFailed: Boolean = false,
    val releaseRequest: ReleaseRequest? = null,
    /** The last recording could not be added to the list yet; a refresh tries again. */
    val lastVideoMissing: Boolean = false,
) {
    fun clip(id: String): Recording? = trips?.firstNotNullOfOrNull { trip -> trip.clips.find { it.id == id } }

    fun hasLog(tripId: Long) = tripId in loggedTrips || tripId in phoneLoggedTrips || tripId in impactTestedTrips

    /** Whether there is more to see of the trip than its videos. */
    fun hasDetails(tripId: Long) = hasLog(tripId) || tripId in moments

    /** Whether the logs of the trip are deleted with these videos, because no other video of it is left. */
    fun deletesLogs(request: DeleteRequest): Boolean {
        val deleted = when (request) {
            is DeleteRequest.Clip -> listOf(request.clip)
            is DeleteRequest.WholeTrip -> request.clips
        }
        val tripId = deleted.first().tripId
        val left = trips?.find { it.id == tripId }?.clips.orEmpty().map { it.id } - deleted.map { it.id }.toSet()
        return hasLog(tripId) && tripId != runningTripId && left.isEmpty()
    }

    /** The clip and those after it, without any that cannot be played. */
    fun playlistFrom(clipId: String): List<String> {
        val clips = trips?.map { it.clips }?.find { clips -> clips.any { it.id == clipId } }.orEmpty()
        return clips.dropWhile { it.id != clipId }.filter { it.durationMs != null }.map { it.id }
    }
}

class GalleryViewModel(
    private val repository: RecordingRepository,
    private val cleanup: VideoCleanup,
    session: StateFlow<SessionState>,
    loggedTrips: StateFlow<Set<Long>?>,
    phoneLoggedTrips: StateFlow<Set<Long>?>,
    impactTestedTrips: StateFlow<Set<Long>?>,
    moments: Flow<Map<Long, List<Moment>>>,
    /** The user has deleted this video, and it is gone. */
    private val onDeleted: (Recording) -> Unit,
) : ViewModel() {

    private val screenState = MutableStateFlow(GalleryUiState())

    val uiState: StateFlow<GalleryUiState> =
        combine(
            repository.recordings.map { recordings -> recordings?.let(::tripsOf) },
            session.map { it.currentTripId }.distinctUntilChanged(),
            combine(loggedTrips, phoneLoggedTrips, impactTestedTrips, ::Triple),
            combine(moments, repository.lateCommits, ::Pair),
            screenState,
        ) { trips, runningTripId, (logged, phoneLogged, impactTested), (moments, lateCommits), state ->
            state.copy(
                trips = trips,
                runningTripId = runningTripId,
                loggedTrips = logged.orEmpty(),
                phoneLoggedTrips = phoneLogged.orEmpty(),
                impactTestedTrips = impactTested.orEmpty(),
                moments = moments,
                hasUnsavedVideos = LateCommit.Waiting in lateCommits.values,
            )
        }
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                GalleryUiState(
                    repository.recordings.value?.let(::tripsOf),
                    session.value.currentTripId,
                    loggedTrips.value.orEmpty(),
                    phoneLoggedTrips.value.orEmpty(),
                    impactTestedTrips.value.orEmpty(),
                ),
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
        viewModelScope.launch { loadRecordings() }
    }

    private suspend fun loadRecordings() {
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

    suspend fun thumbnail(recordingId: String): ByteArray? = repository.thumbnail(recordingId)

    /** While a clip is in a playlist, it is not deleted automatically. */
    fun setPlaylist(clipIds: List<String>) = cleanup.setInUse(VideoHolder.Player, clipIds.toSet())

    fun setKept(clip: Recording, kept: Boolean) {
        val period = if (kept) null else cleanup.periodPassedBy(clip)
        if (period != null) {
            screenState.update { it.copy(releaseRequest = ReleaseRequest(clip, period)) }
        } else {
            changeKept(clip, kept)
        }
    }

    fun confirmRelease() {
        val clip = screenState.value.releaseRequest?.clip ?: return
        cancelRelease()
        changeKept(clip, kept = false)
    }

    fun cancelRelease() {
        screenState.update { it.copy(releaseRequest = null) }
    }

    private fun changeKept(clip: Recording, kept: Boolean) {
        viewModelScope.launch {
            val changed = repository.setKept(clip.id, kept)
            screenState.update { it.copy(keepFailed = !changed) }
        }
    }

    fun dismissKeepError() {
        screenState.update { it.copy(keepFailed = false) }
    }

    fun askToDelete(clip: Recording) = ask(DeleteRequest.Clip(clip))

    /** Kept clips stay, so there is nothing to ask if every clip is kept. */
    fun askToDelete(trip: Trip) {
        val (kept, others) = trip.clips.partition { it.isKept }
        if (others.isNotEmpty()) ask(DeleteRequest.WholeTrip(others, kept.size))
    }

    private fun ask(request: DeleteRequest) {
        screenState.update { it.copy(deleteRequest = request, failedDeletions = 0) }
    }

    fun cancelDelete() {
        screenState.update { it.copy(deleteRequest = null) }
    }

    fun confirmDelete() {
        val request = screenState.value.deleteRequest ?: return
        cancelDelete()
        viewModelScope.launch {
            val remaining = when (request) {
                is DeleteRequest.Clip -> listOf(request.clip).filterNot { delete(it, repository::delete) }
                is DeleteRequest.WholeTrip -> request.clips.filterNot { delete(it, repository::deleteUnlessKept) }
            }
            if (remaining.isEmpty()) return@launch
            // Somebody else may have deleted or kept a clip first, which is no failure.
            loadRecordings()
            val current = repository.recordings.value.orEmpty().associateBy { it.id }
            val failed = remaining.count {
                val clip = current[it.id]
                clip != null && (request is DeleteRequest.Clip || !clip.isKept)
            }
            screenState.update { it.copy(failedDeletions = failed) }
        }
    }

    /** What is deleted is also reported, even if the screen is closed meanwhile. */
    private suspend fun delete(clip: Recording, action: suspend (String) -> Boolean): Boolean = withContext(NonCancellable) {
        action(clip.id).also { isDeleted -> if (isDeleted) onDeleted(clip) }
    }

    fun dismissDeleteError() {
        screenState.update { it.copy(failedDeletions = 0) }
    }
}
