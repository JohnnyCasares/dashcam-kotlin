package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Logs battery, heat and how smoothly the clips follow each other, if the user wants that. It only watches the
 * recording, which knows nothing of it: whatever goes wrong here is a missing row and nothing else. It has no timer
 * of its own either, but goes by what the recording reports.
 */
class PhoneLogger(
    private val session: StateFlow<SessionState>,
    private val settings: StateFlow<AppSettings>,
    private val isAppInFront: StateFlow<Boolean>,
    private val phone: PhoneMonitor,
    private val camera: CameraMonitor,
    private val locationIntervalMs: () -> Long?,
    private val cool: StateFlow<CoolState?>,
    private val store: PhoneLogStore,
    scope: CoroutineScope,
    private val onProblem: (Throwable) -> Unit,
) {
    private enum class Task { Wait, Log, End }

    /** Keeps what was so at the moment, because writing the row can take until the recording is over. */
    private inner class Cause(
        val event: PhoneLogEvent,
        val phase: Phase = session.value.phase,
        val clip: ClipFigures? = null,
        val isAppInFront: Boolean = this@PhoneLogger.isAppInFront.value,
        val coolState: CoolState? = cool.value,
    ) {
        val cameraFigures = camera.read()
        val locationIntervalMs = this@PhoneLogger.locationIntervalMs()
    }

    init {
        scope.launch {
            session.map { it.currentTripId }.distinctUntilChanged().collect { tripId ->
                if (tripId != null) followTrip(tripId)
            }
        }
    }

    private suspend fun followTrip(tripId: Long) {
        // Read now, because the user can change it for the next recording.
        val setup = RecordingSetup(settings.value)
        do {
            val next = combine(session, settings) { _, _ -> taskFor(tripId) }.first { it != Task.Wait }
        } while (next == Task.Log && log(tripId, setup))
    }

    private fun taskFor(tripId: Long) = when {
        session.value.currentTripId != tripId -> Task.End
        settings.value.logPhone -> Task.Log
        else -> Task.Wait
    }

    /** False after a failure that would come again. */
    private suspend fun log(tripId: Long, setup: RecordingSetup): Boolean = try {
        writeRows(tripId, setup)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // Would otherwise end the app, and the recording with it.
        onProblem(e)
        false
    }

    /** Until the trip is saved or the user turns the log off. */
    private suspend fun writeRows(tripId: Long, setup: RecordingSetup) = coroutineScope {
        val causes = Channel<Cause>(Channel.UNLIMITED)
        val phoneEvents = launch {
            try {
                phone.events().collect { causes.trySend(Cause(it)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onProblem(e)
            }
        }
        val finishedClips = launch {
            camera.finishedClips.collect {
                if (it.tripId == tripId) causes.trySend(Cause(PhoneLogEvent.Clip, clip = it))
            }
        }
        val appSwitches = launch {
            isAppInFront.drop(1).collect {
                causes.trySend(Cause(if (it) PhoneLogEvent.AppFront else PhoneLogEvent.AppBehind, isAppInFront = it))
            }
        }
        val coolChanges = launch {
            var level = cool.value?.level ?: CoolLevel.Normal
            cool.filterNotNull().collect {
                if (it.level == level) return@collect
                level = it.level
                causes.trySend(Cause(PhoneLogEvent.Cool, coolState = it))
            }
        }
        launch {
            var nextMs: Long? = null
            var isRearOnlyLogged = false
            var recording: Phase? = null
            combine(session, settings) { _, _ -> taskFor(tripId) to session.value.phase }.first { (task, phase) ->
                val due = nextMs
                when {
                    task != Task.Log -> Unit
                    phase is Phase.Recording && (due == null || phase.elapsedMs >= due) -> {
                        nextMs = phase.elapsedMs + INTERVAL_MS
                        causes.trySend(Cause(if (due == null) PhoneLogEvent.Start else PhoneLogEvent.Regular, phase))
                        if (session.value.isFrontCameraOff && !isRearOnlyLogged) {
                            isRearOnlyLogged = true
                            causes.trySend(Cause(PhoneLogEvent.RearOnly, phase))
                        }
                    }
                    phase !is Phase.Recording && due != null -> {
                        // The same trip can go on with another recording.
                        nextMs = null
                        // Only a recording that ends for good says how long it was.
                        causes.trySend(Cause(PhoneLogEvent.Stop, phase.takeIf { it is Phase.Stopping } ?: recording ?: phase))
                    }
                }
                if (phase is Phase.Recording) recording = phase
                task != Task.Log
            }
            // What was reported until now is still written.
            causes.close()
        }

        // Made with the first row, because the sizes are only known once the camera is open.
        val head by lazy(LazyThreadSafetyMode.NONE) { PhoneLogCsv.head(phone.description, setup, camera.sizes) }
        val pending = StringBuilder()
        for (cause in causes) {
            try {
                pending.append(PhoneLogCsv.row(rowFor(tripId, cause)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onProblem(e)
            }
            write(tripId, head, pending)
        }
        write(tripId, head, pending)
        phoneEvents.cancel()
        finishedClips.cancel()
        appSwitches.cancel()
        coolChanges.cancel()
    }

    private suspend fun rowFor(tripId: Long, cause: Cause): PhoneLogRow {
        return PhoneLogRow(
            timeMs = phone.timeMs(tripId),
            event = cause.event,
            recordedMs = cause.phase.recordedMs,
            sound = (cause.phase as? Phase.Recording)?.sound,
            logsTrip = settings.value.logTrips,
            phone = phone.read(),
            clip = cause.clip,
            isAppInFront = cause.isAppInFront,
            camera = cause.cameraFigures,
            locationIntervalMs = cause.locationIntervalMs,
            cool = cause.coolState,
            testsImpacts = settings.value.testsImpacts,
        )
    }

    /** After a failure the next row tries again. */
    private suspend fun write(tripId: Long, head: String, pending: StringBuilder) {
        if (pending.isEmpty()) return
        try {
            store.append(tripId, head, pending.toString())
            pending.clear()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem(e)
        }
    }

    private companion object {
        const val INTERVAL_MS = 30_000L
    }
}
