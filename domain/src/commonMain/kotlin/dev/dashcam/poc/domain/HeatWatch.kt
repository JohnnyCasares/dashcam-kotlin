package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Watches how hot the phone gets during a recording, whatever is on the screen. Like [PhoneLogger] it only watches,
 * has no timer of its own, and whatever goes wrong here does not touch the recording.
 */
class HeatWatch(
    private val session: StateFlow<SessionState>,
    private val phone: PhoneMonitor,
    scope: CoroutineScope,
    private val onProblem: (Throwable) -> Unit,
) {
    private val _state = MutableStateFlow<CoolState?>(null)

    /** Null while there is no recording, and if the phone cannot be watched or does not answer. */
    val state: StateFlow<CoolState?> = _state.asStateFlow()

    init {
        scope.launch {
            session.map { it.currentTripId }.distinctUntilChanged().collectLatest { tripId ->
                _state.value = null
                if (tripId != null) watchSafely()
            }
        }
    }

    /** Whatever is thrown here would otherwise end the app, and the recording with it. */
    private suspend fun watchSafely() {
        try {
            watch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _state.value = null
            onProblem(e)
        }
    }

    private suspend fun watch() = coroutineScope {
        val mode = CoolMode(phone.headroomLimits())
        _state.value = mode.state
        val calls = Channel<Unit>(Channel.CONFLATED)
        launch {
            try {
                phone.events().collect { if (it == PhoneLogEvent.Heat) calls.trySend(Unit) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The regular readings go on.
                onProblem(e)
            }
        }
        launch {
            var nextMs = 0L
            session.collect { state ->
                val elapsedMs = (state.phase as? Phase.Recording)?.elapsedMs ?: return@collect
                if (elapsedMs < nextMs) return@collect
                nextMs = elapsedMs + INTERVAL_MS
                calls.trySend(Unit)
            }
        }
        for (call in calls) {
            try {
                // Without an answer nobody knows whether an earlier warning is still true.
                _state.value = phone.readHeat()?.let(mode::next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onProblem(e)
            }
        }
    }

    private companion object {
        const val INTERVAL_MS = 15_000L
    }
}
