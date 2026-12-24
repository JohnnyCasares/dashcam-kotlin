package dev.dashcam.poc.presentation.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dashcam.poc.domain.RoutePoint
import dev.dashcam.poc.domain.TripLogs
import dev.dashcam.poc.domain.TripSummary
import dev.dashcam.poc.domain.TripTrack
import dev.dashcam.poc.domain.route
import dev.dashcam.poc.domain.summary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TripLogView(val summary: TripSummary, val route: List<List<RoutePoint>>)

enum class TripLogRequest { Share, Delete }

enum class TripLogFailure { Unreadable, Share, Delete }

data class TripLogUiState(
    /** Of which trip the rest is. */
    val tripId: Long? = null,
    /** Null while loading, and if nothing can be shown. */
    val view: TripLogView? = null,
    /** What the user is asked to confirm. */
    val request: TripLogRequest? = null,
    val failure: TripLogFailure? = null,
)

/** The log on the trip screen. */
class TripLogViewModel(
    private val logs: TripLogs,
    private val background: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _uiState = MutableStateFlow(TripLogUiState())
    val uiState: StateFlow<TripLogUiState> = _uiState.asStateFlow()

    /** Again for the same trip shows what was added. */
    suspend fun load(tripId: Long) {
        _uiState.update { if (it.tripId == tripId) it else TripLogUiState(tripId) }
        val view = try {
            withContext(background) { logs.read(tripId)?.let(::viewOf) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        _uiState.update {
            when {
                it.tripId != tripId -> it
                view != null -> it.copy(view = view, failure = it.failure.takeIf { failure -> failure != TripLogFailure.Unreadable })
                else -> it.copy(view = null, failure = TripLogFailure.Unreadable)
            }
        }
    }

    fun ask(request: TripLogRequest) = _uiState.update { it.copy(request = request, failure = null) }

    fun cancel() = _uiState.update { it.copy(request = null) }

    fun confirm() {
        val (tripId, _, request) = _uiState.value
        if (tripId == null || request == null) return
        cancel()
        viewModelScope.launch {
            val isDone = try {
                when (request) {
                    TripLogRequest.Share -> share(tripId)
                    TripLogRequest.Delete -> logs.delete(tripId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (isDone) return@launch
            val failure = if (request == TripLogRequest.Share) TripLogFailure.Share else TripLogFailure.Delete
            _uiState.update { if (it.tripId == tripId) it.copy(failure = failure) else it }
        }
    }

    private suspend fun share(tripId: Long): Boolean {
        val track = logs.read(tripId)?.takeIf { it.segments.isNotEmpty() } ?: return false
        logs.share(track)
        return true
    }

    private fun viewOf(track: TripTrack) = track.summary()?.let { TripLogView(it, track.route()) }
}
