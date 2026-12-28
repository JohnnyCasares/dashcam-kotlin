package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Watches how hot the phone is while the camera is in use. During a recording it has no timer of its own, but goes by
 * what the recording reports, because that works behind other apps and with the screen off too.
 */
class HeatWatch(
    private val session: StateFlow<SessionState>,
    private val phone: PhoneMonitor,
    scope: CoroutineScope,
    private val onProblem: (Throwable) -> Unit,
) {
    private val _state = MutableStateFlow<CoolState?>(null)

    /** Null while the camera is not in use, and if the phone cannot be watched or does not answer. */
    val state: StateFlow<CoolState?> = _state.asStateFlow()

    init {
        scope.launch {
            session.map { it.phase.usesCamera }.distinctUntilChanged().collectLatest { isInUse ->
                _state.value = null
                if (isInUse) watchSafely()
            }
        }
    }

    private val Phase.usesCamera get() = this !is Phase.CameraOff && this !is Phase.Failed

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
            session.map { it.phase is Phase.Recording }.distinctUntilChanged().collectLatest { isRecording ->
                if (isRecording) callWithProgress(calls) else callRegularly(calls)
            }
        }
        for (call in calls) {
            try {
                // Without an answer nobody knows whether an earlier warning is still true.
                _state.value = phone.readHeat()?.let(mode::next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = _state.value?.let { it.copy(isReached = it.level == CoolLevel.Normal) }
                onProblem(e)
            }
        }
    }

    private suspend fun callWithProgress(calls: SendChannel<Unit>) {
        var nextMs = 0L
        session.collect { state ->
            val elapsedMs = (state.phase as? Phase.Recording)?.elapsedMs ?: return@collect
            if (elapsedMs < nextMs) return@collect
            nextMs = elapsedMs + INTERVAL_MS
            calls.trySend(Unit)
        }
    }

    private suspend fun callRegularly(calls: SendChannel<Unit>) {
        while (true) {
            calls.trySend(Unit)
            delay(INTERVAL_MS)
        }
    }

    private companion object {
        const val INTERVAL_MS = 15_000L
    }
}
