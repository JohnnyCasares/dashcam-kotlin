package dev.dashcam.poc.presentation.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LogRequest { Share, Delete }

enum class LogFailure { Unreadable, Share, Delete }

data class LogUiState<V>(
    /** Of which trip the rest is. */
    val tripId: Long? = null,
    /** For the first time. */
    val isLoading: Boolean = true,
    /** Null while loading, and if nothing can be shown. */
    val view: V? = null,
    /** What the user is asked to confirm. */
    val request: LogRequest? = null,
    val failure: LogFailure? = null,
) {
    /** For the first moment on the page of another trip. */
    fun of(tripId: Long): LogUiState<V> = if (this.tripId == tripId) this else LogUiState(tripId)
}

/** One of the logs on the trip screen, of which [V] is shown. */
abstract class LogViewModel<V : Any>(private val background: CoroutineDispatcher) : ViewModel() {
    private val _uiState = MutableStateFlow(LogUiState<V>())
    val uiState: StateFlow<LogUiState<V>> = _uiState.asStateFlow()

    /** Null if there is nothing to show. Can throw. */
    protected abstract suspend fun read(tripId: Long): V?

    /** False if there is nothing to share. Can throw. */
    protected abstract suspend fun share(tripId: Long): Boolean

    /** False if it is still there. */
    protected abstract suspend fun delete(tripId: Long): Boolean

    /** Again for the same trip shows what was added. */
    suspend fun load(tripId: Long) {
        _uiState.update { if (it.tripId == tripId) it else LogUiState(tripId) }
        val view = try {
            withContext(background) { read(tripId) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        _uiState.update {
            when {
                it.tripId != tripId -> it
                view != null -> it.copy(isLoading = false, view = view, failure = it.failure.takeIf { failure -> failure != LogFailure.Unreadable })
                else -> it.copy(isLoading = false, view = null, failure = LogFailure.Unreadable)
            }
        }
    }

    fun ask(request: LogRequest) = _uiState.update { it.copy(request = request, failure = null) }

    fun cancel() = _uiState.update { it.copy(request = null) }

    fun confirm() {
        val state = _uiState.value
        val tripId = state.tripId
        val request = state.request
        if (tripId == null || request == null) return
        cancel()
        viewModelScope.launch {
            val isDone = try {
                when (request) {
                    LogRequest.Share -> share(tripId)
                    LogRequest.Delete -> delete(tripId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (isDone) return@launch
            val failure = if (request == LogRequest.Share) LogFailure.Share else LogFailure.Delete
            _uiState.update { if (it.tripId == tripId) it.copy(failure = failure) else it }
        }
    }
}
