package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * While a trip is recorded, notes when [ImpactDetector] reacts, if the user wants that. **Nothing follows from it:** no
 * video is protected, nobody is told. It only watches the recording, which knows nothing of it: whatever goes wrong here
 * is a missing line and nothing else. See docs/PLAN-V12.md, part C.
 */
class ImpactTest(
    session: StateFlow<SessionState>,
    settings: StateFlow<AppSettings>,
    private val source: AccelerationSource,
    private val store: ImpactLogStore,
    private val totals: ImpactTotalsStore,
    private val phone: PhoneMonitor,
    private val freeBytes: suspend () -> Long,
    /** Where a recording ends for want of space. */
    private val minFreeBytes: Long,
    scope: CoroutineScope,
    private val background: CoroutineDispatcher,
    private val onProblem: (Throwable) -> Unit,
) {
    /** A trip can be listened to several times, if the test is turned off and on again. */
    private var trip = Trip(id = 0)

    init {
        source.sensor?.let { sensor ->
            scope.launch {
                combine(session, settings) { session, settings ->
                    session.currentTripId.takeIf { session.isTripGoingOn && settings.testsImpacts }
                }.distinctUntilChanged().collectLatest { tripId ->
                    if (tripId == null) return@collectLatest
                    if (trip.id != tripId) trip = Trip(tripId)
                    attempt(onProblem) { withContext(background) { listen(trip, sensor) } }
                }
            }
        }
    }

    private class Trip(val id: Long) {
        var counts = ImpactCounts()
        var lastNearlyNs: Long? = null
        var nearlyLines = 0

        /** What could not be written yet. */
        val pending = StringBuilder()
    }

    /** Until cancelled, or until the sensor fails. */
    private suspend fun listen(trip: Trip, sensor: AccelerationSensor) {
        val head = ImpactLogCsv.head(phone.description, sensor)
        val notes = ImpactNotes()
        val before = trip.counts
        var reportedMs = 0L

        fun count() {
            trip.counts = trip.counts.copy(
                listenedMs = before.listenedMs + notes.listenedMs,
                values = before.values + notes.count,
                longestGapMs = maxOf(before.longestGapMs, notes.longestGapMs),
            )
        }

        suspend fun report(event: ImpactLogEvent) {
            count()
            totals.add(notes.listenedMs - reportedMs, reactions = 0)
            reportedMs = notes.listenedMs
            write(trip, head, ImpactLogCsv.row(ImpactLogRow(phone.timeMs(trip.id), event, trip.counts)))
        }

        suspend fun note(note: ImpactNote) {
            count()
            write(trip, head, linesFor(trip, note) ?: return)
        }

        // What has begun is also finished, so that nothing is counted or written twice.
        suspend fun finishing(action: suspend () -> Unit) = withContext(NonCancellable) { action() }

        finishing { report(ImpactLogEvent.Start) }
        try {
            source.values().collect { value ->
                val new = notes.add(value)
                if (new.isNotEmpty()) finishing { new.forEach { note(it) } }
                if (notes.listenedMs - reportedMs >= REPORT_MS) finishing { report(ImpactLogEvent.Listened) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onProblem(e)
            finishing { report(ImpactLogEvent.Failed) }
        } finally {
            finishing {
                notes.finish().forEach { note(it) }
                report(ImpactLogEvent.End)
            }
        }
    }

    /** Null if it is only counted. */
    private suspend fun linesFor(trip: Trip, note: ImpactNote): String? {
        val timeMs = source.timeMs(trip.id, note.timeNs)
        return when (note) {
            is ImpactNote.Reaction -> {
                trip.counts = trip.counts.copy(reactions = trip.counts.reactions + 1)
                totals.add(listenedMs = 0, reactions = 1)
                if (trip.counts.reactions > MAX_REACTIONS) return null
                val values = if (hasRoomForValues(trip)) ImpactLogCsv.values(note.values, note.timeNs) else ""
                ImpactLogCsv.row(ImpactLogRow(timeMs, ImpactLogEvent.Reaction, trip.counts, note.figures)) + values
            }
            is ImpactNote.Nearly -> {
                trip.counts = trip.counts.copy(nearly = trip.counts.nearly + 1)
                val isTooSoon = trip.lastNearlyNs?.let { note.timeNs - it < NEARLY_INTERVAL_NS } == true
                if (isTooSoon || trip.nearlyLines >= MAX_NEARLY) return null
                trip.lastNearlyNs = note.timeNs
                trip.nearlyLines++
                ImpactLogCsv.row(ImpactLogRow(timeMs, ImpactLogEvent.Nearly, trip.counts, note.figures))
            }
        }
    }

    private suspend fun hasRoomForValues(trip: Trip): Boolean =
        trip.counts.reactions <= MAX_WITH_VALUES && orNull { store.sizeBytes() }?.let { it < MAX_BYTES } == true

    /** After a failure the next line tries again. The videos need the last space more. */
    private suspend fun write(trip: Trip, head: String, lines: String) {
        trip.pending.append(lines)
        if (orNull { freeBytes() }?.let { it >= minFreeBytes } != true) {
            trip.pending.clear()
            return
        }
        orNull {
            store.append(trip.id, head, trip.pending.toString())
            trip.pending.clear()
        }
    }

    private suspend fun <T> orNull(action: suspend () -> T): T? = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem(e)
        null
    }

    companion object {
        /** Of all logs together. Then no more values are written, only lines. */
        const val MAX_BYTES = 20_000_000L

        private const val REPORT_MS = 10 * 60_000L
        private const val MAX_REACTIONS = 1_000
        private const val MAX_WITH_VALUES = 50
        private const val MAX_NEARLY = 300
        private const val NEARLY_INTERVAL_NS = 30_000_000_000L
    }
}
