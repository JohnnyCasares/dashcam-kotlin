package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

/**
 * Logs where the phone is while a trip is recorded, if the user wants that. It only watches the
 * recording, which knows nothing of it: whatever goes wrong here is a gap in the log and nothing else.
 */
class TripLogger(
    session: StateFlow<SessionState>,
    settings: StateFlow<AppSettings>,
    private val permissions: PermissionGateway,
    private val source: LocationSource,
    private val store: TripLogStore,
    coolLevel: StateFlow<CoolLevel>,
    scope: CoroutineScope,
    private val onProblem: (Throwable) -> Unit,
) {
    private enum class Access { None, Approximate, Precise }

    private data class Task(val tripId: Long, val access: Access)

    private val access = MutableStateFlow(currentAccess())

    private val intervalMs = coolLevel.map(::intervalFor)
        .stateIn(scope, SharingStarted.Eagerly, intervalFor(coolLevel.value))

    private val _state = MutableStateFlow(TripLogState.Off)
    val state: StateFlow<TripLogState> = _state.asStateFlow()

    /** The switch for the whole phone. */
    val isPhoneLocationOn: Boolean get() = source.isTurnedOn()

    /** Whether a recording has to be able to log, also in the background. */
    val needsLocation: StateFlow<Boolean> = combine(settings, access, ::needsLocation)
        .stateIn(scope, SharingStarted.Eagerly, needsLocation(settings.value, access.value))

    init {
        scope.launch {
            combine(
                session.map { state -> state.currentTripId.takeIf { state.isTripGoingOn } }.distinctUntilChanged(),
                settings.map { it.logTrips }.distinctUntilChanged(),
                access,
            ) { tripId, isWanted, access -> if (tripId == null || !isWanted) null else Task(tripId, access) }
                .distinctUntilChanged()
                .collectLatest { task ->
                    if (task == null) _state.value = TripLogState.Off else logSafely(task)
                }
        }
    }

    /** Call after a request for the permission, and when the user may have changed it elsewhere. */
    fun refreshAccess() {
        access.value = currentAccess()
    }

    /** While a recording starts again, the car goes on, and so does the line on the map. */
    private val SessionState.isTripGoingOn get() = phase is Phase.Recording || isStartingAgain

    /** Curves get a little shorter on a warm phone, but nothing is missing. */
    private fun intervalFor(level: CoolLevel) = if (level >= CoolLevel.Warm) INTERVAL_WHEN_WARM_MS else INTERVAL_MS

    private fun currentAccess(): Access {
        val permissions = permissions.current()
        return when {
            permissions.location != PermissionStatus.Granted -> Access.None
            permissions.preciseLocation != PermissionStatus.Granted -> Access.Approximate
            else -> Access.Precise
        }
    }

    private fun needsLocation(settings: AppSettings, access: Access) = settings.logTrips && access != Access.None

    /** Whatever is thrown here would otherwise end the app, and the recording with it. */
    private suspend fun logSafely(task: Task) {
        try {
            log(task)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _state.value = TripLogState.Unavailable
            onProblem(e)
        }
    }

    private suspend fun log(task: Task) {
        if (task.access == Access.None) {
            _state.value = TripLogState.NotAllowed
            return
        }
        val points = PendingPoints(task.tripId)
        try {
            coroutineScope {
                val writing = launch {
                    while (true) {
                        delay(WRITE_INTERVAL)
                        points.write()
                    }
                }
                while (collect(points, task)) delay(RETRY_INTERVAL)
                writing.cancel()
            }
        } finally {
            points.write()
        }
    }

    /** Until the phone fails. False if there is no use in trying again. */
    private suspend fun collect(points: PendingPoints, task: Task): Boolean {
        val isPrecise = task.access == Access.Precise
        var isAvailable = true
        val waiting = if (isPrecise) TripLogState.Searching else TripLogState.Approximate
        _state.value = waiting
        try {
            coroutineScope {
                var signalLoss: Job? = null
                source.updates(task.tripId, isPrecise, intervalMs).collect { update ->
                    when (update) {
                        is LocationUpdate.Switched -> {
                            signalLoss?.cancel()
                            _state.value = if (update.isOn) waiting else TripLogState.TurnedOff
                        }
                        LocationUpdate.Unavailable -> isAvailable = false
                        is LocationUpdate.Position -> {
                            if (update.age > MAX_AGE || !points.add(update.point)) return@collect
                            if (!isPrecise) {
                                _state.value = TripLogState.Approximate
                            } else if (update.point.isUsable) {
                                _state.value = TripLogState.Logging
                                signalLoss?.cancel()
                                signalLoss = launch {
                                    delay(maxOf(SIGNAL_LOSS_MS, 3 * intervalMs.value))
                                    _state.value = TripLogState.Searching
                                }
                            }
                        }
                    }
                }
                signalLoss?.cancel()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem(e)
        }
        _state.value = if (isAvailable) waiting else TripLogState.Unavailable
        return isAvailable
    }

    /** What is not in the file yet. Used on one thread; only the writing happens elsewhere. */
    private inner class PendingPoints(private val tripId: Long) {
        private val segments = mutableListOf<MutableList<TrackPoint>>()

        /** The first segment goes on where the file ends. */
        private var isContinued = false
        private var lastSeen: TrackPoint? = null
        private var lastAdded: TrackPoint? = null

        /** False if the position makes no sense. */
        fun add(position: TrackPoint): Boolean {
            val last = lastSeen
            val point = position.copy(speed = sensible(position.speed), accuracy = sensible(position.accuracy))
            if (!isPlausible(point) || last != null && point.timeMs <= last.timeMs) return false
            lastSeen = point
            val isNewSegment = last == null || point.timeMs - last.timeMs > MAX_PAUSE_MS
            if (!isNewSegment && !isWorthAdding(point)) return true
            lastAdded = point
            if (isNewSegment) {
                segments += mutableListOf(point)
            } else if (segments.isEmpty()) {
                segments += mutableListOf(point)
                isContinued = true
            } else {
                segments.last() += point
            }
            return true
        }

        /** While the car stands, one in a while is enough. */
        private fun isWorthAdding(point: TrackPoint): Boolean {
            val added = lastAdded ?: return true
            val isStanding = point.speed != null && point.speed < STANDING_SPEED
            return !isStanding || point.timeMs - added.timeMs >= STANDING_INTERVAL_MS
        }

        /** Finished once begun, so that nothing is written twice. After a failure the next call tries again. */
        suspend fun write() = withContext(NonCancellable) {
            if (segments.isEmpty()) return@withContext
            val written = segments.toList()
            val wasContinued = isContinued
            segments.clear()
            isContinued = false
            try {
                store.append(tripId, TripTrack(written), wasContinued)
            } catch (e: Exception) {
                onProblem(e)
                // Positions can have come in meanwhile.
                if (isContinued) written.last() += segments.removeAt(0)
                segments.addAll(0, written)
                isContinued = wasContinued
            }
        }
    }

    private fun isPlausible(point: TrackPoint): Boolean =
        // Not a number is never in a range.
        abs(point.latitude) <= 90 && abs(point.longitude) <= 180 &&
            // In the sea, and what some phones say when they know nothing.
            !(point.latitude == 0.0 && point.longitude == 0.0)

    /** Null for what cannot be measured, and so must not be stored. */
    private fun sensible(measured: Float?): Float? = measured?.takeIf { it.isFinite() && it >= 0 }

    private companion object {
        val WRITE_INTERVAL = 5.seconds
        val RETRY_INTERVAL = 30.seconds
        val MAX_AGE = 10.seconds
        const val INTERVAL_MS = 1_000L
        const val INTERVAL_WHEN_WARM_MS = 5_000L
        const val SIGNAL_LOSS_MS = 10_000L
        const val MAX_PAUSE_MS = 30_000
        const val STANDING_INTERVAL_MS = 10_000

        /** Metres per second. */
        const val STANDING_SPEED = 1f
    }
}
