package dev.dashcam.poc.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class TripLoggerTest {
    private val recording = SessionState(
        Phase.Recording(elapsedMs = 0, sound = Sound.On, continuesInBackground = true),
        currentTripId = TRIP,
    )
    private val session = MutableStateFlow(SessionState(Phase.Ready))
    private val settings = MutableStateFlow(AppSettings(logTrips = true))
    private val permissions = FakePermissionGateway(access(PermissionStatus.Granted, PermissionStatus.Granted))
    private val source = FakeLocationSource()
    private val store = FakeTripLogStore()
    private val problems = mutableListOf<Throwable>()
    private val coolLevel = MutableStateFlow(CoolLevel.Normal)
    private lateinit var logger: TripLogger

    private fun access(location: PermissionStatus, precise: PermissionStatus) = PermissionState(
        PermissionStatus.Granted, PermissionStatus.Granted, PermissionStatus.Granted, location, precise,
    )

    private fun loggerTest(block: suspend TestScope.() -> Unit) = runTest {
        logger = TripLogger(session, settings, permissions, source, store, coolLevel, backgroundScope, problems::add)
        runCurrent()
        block()
    }

    private fun TestScope.start() {
        session.value = recording
        runCurrent()
    }

    private fun TestScope.position(
        seconds: Int,
        speed: Float = 20f,
        accuracy: Float = 5f,
        age: Duration = Duration.ZERO,
        latitude: Double = 25.0,
    ) {
        source.emit(LocationUpdate.Position(point(seconds * 1_000L, latitude, speed = speed, accuracy = accuracy), age))
        runCurrent()
    }

    /** The times in seconds, by segment. */
    private fun logged() = store.logs[TRIP]?.segments?.map { segment -> segment.map { it.timeMs / 1_000 } }

    @Test
    fun onAWarmPhoneItAsksLessOftenInTheSameSegment() = loggerTest {
        start()
        assertEquals(1_000L, source.intervalMs)
        position(1)
        position(2)
        coolLevel.value = CoolLevel.Warm
        runCurrent()
        assertEquals(5_000L, source.intervalMs)
        for (seconds in 7..27 step 5) {
            advanceTimeBy(5.seconds)
            position(seconds)
            assertEquals(TripLogState.Logging, logger.state.value)
        }
        coolLevel.value = CoolLevel.VeryHot
        runCurrent()
        assertEquals(5_000L, source.intervalMs)
        coolLevel.value = CoolLevel.Normal
        runCurrent()
        assertEquals(1_000L, source.intervalMs)
        position(28)
        assertEquals(1, source.requests.size, "Nothing began anew")
        session.value = SessionState(Phase.Ready)
        runCurrent()
        assertEquals(listOf(listOf(1L, 2L, 7L, 12L, 17L, 22L, 27L, 28L)), logged())
    }

    @Test
    fun theSignalIsLostAfterThreeIntervalsButNotBeforeTenSeconds() = loggerTest {
        start()
        for ((level, seconds) in listOf(CoolLevel.Normal to 10, CoolLevel.Warm to 15)) {
            coolLevel.value = level
            runCurrent()
            position(seconds)
            advanceTimeBy(seconds.seconds)
            assertEquals(TripLogState.Logging, logger.state.value, "$level")
            runCurrent()
            assertEquals(TripLogState.Searching, logger.state.value, "$level")
        }
    }

    @Test
    fun logsOnlyWhileRecording() = loggerTest {
        assertEquals(TripLogState.Off, logger.state.value)
        assertFalse(source.isCollected)
        start()
        assertEquals(TripLogState.Searching, logger.state.value)
        position(1)
        position(2)
        assertEquals(TripLogState.Logging, logger.state.value)
        session.value = SessionState(Phase.Stopping(StopReason.User, 0), currentTripId = TRIP)
        runCurrent()
        assertFalse(source.isCollected)
        assertEquals(TripLogState.Off, logger.state.value)
        assertEquals(listOf(listOf(1L, 2L)), logged())
    }

    @Test
    fun aRecordingThatStartsAgainLeavesNoBreakInTheLine() = loggerTest {
        start()
        position(1)
        session.value = SessionState(Phase.Starting, currentTripId = TRIP, restart = Restart.VeryHot)
        runCurrent()
        position(2)
        assertEquals(TripLogState.Logging, logger.state.value)
        session.value = recording.copy(recordingStartMs = TRIP + 3_000)
        runCurrent()
        position(3)
        session.value = SessionState(Phase.Ready)
        runCurrent()
        assertEquals(listOf(listOf(1L, 2L, 3L)), logged())
        assertEquals(1, source.requests.size)
    }

    @Test
    fun aRecordingThatHasNotBegunYetIsNotLogged() = loggerTest {
        session.value = SessionState(Phase.Starting, currentTripId = TRIP)
        runCurrent()
        assertFalse(source.isCollected)
    }

    @Test
    fun doesNothingUnlessWanted() = loggerTest {
        settings.value = AppSettings()
        start()
        assertTrue(source.requests.isEmpty())
        assertEquals(TripLogState.Off, logger.state.value)
        assertFalse(logger.needsLocation.value)
    }

    @Test
    fun aKilledAppLosesOnlySeconds() = loggerTest {
        start()
        for (i in 1..12) {
            position(i)
            advanceTimeBy(1.seconds)
        }
        assertEquals(listOf((1L..10L).toList()), logged())
    }

    @Test
    fun canBeTurnedOffAndOnWhileRecording() = loggerTest {
        start()
        position(1)
        settings.value = AppSettings()
        runCurrent()
        assertFalse(source.isCollected)
        assertEquals(TripLogState.Off, logger.state.value)
        assertEquals(listOf(listOf(1L)), logged())
        settings.value = AppSettings(logTrips = true)
        runCurrent()
        position(5)
        advanceTimeBy(6.seconds)
        assertEquals(listOf(listOf(1L), listOf(5L)), logged(), "What the user did not want logged is a gap")
    }

    @Test
    fun aLongPauseStartsANewSegment() = loggerTest {
        start()
        position(1)
        position(31)
        advanceTimeBy(6.seconds)
        position(62)
        position(63)
        advanceTimeBy(5.seconds)
        assertEquals(listOf(listOf(1L, 31L), listOf(62L, 63L)), logged())
    }

    @Test
    fun standingNeedsFewPoints() = loggerTest {
        start()
        for (i in 1..30) position(i, speed = 0.2f)
        position(31, speed = 5f)
        advanceTimeBy(6.seconds)
        assertEquals(listOf(listOf(1L, 11L, 21L, 31L)), logged())
    }

    @Test
    fun aLongStopIsNoGap() = loggerTest {
        start()
        for (i in 1..100) {
            position(i, speed = 0f)
            advanceTimeBy(1.seconds)
        }
        assertEquals(1, logged()!!.size)
    }

    @Test
    fun positionsWithoutSenseAreRefused() = loggerTest {
        start()
        position(1, latitude = Double.NaN)
        position(2, latitude = 91.0)
        position(3, age = 11.seconds)
        source.emit(LocationUpdate.Position(point(4_000, 0.0, 0.0), Duration.ZERO))
        runCurrent()
        assertEquals(TripLogState.Searching, logger.state.value)
        position(10)
        position(10)
        position(9)
        advanceTimeBy(6.seconds)
        assertEquals(listOf(listOf(10L)), logged())
    }

    @Test
    fun aLostSignalIsShown() = loggerTest {
        start()
        position(1)
        advanceTimeBy(9.seconds)
        assertEquals(TripLogState.Logging, logger.state.value)
        advanceTimeBy(2.seconds)
        assertEquals(TripLogState.Searching, logger.state.value)
        position(13, accuracy = 400f)
        assertEquals(TripLogState.Searching, logger.state.value)
        position(14)
        assertEquals(TripLogState.Logging, logger.state.value)
    }

    @Test
    fun thePhonesOwnSwitchIsShown() = loggerTest {
        start()
        position(1)
        source.emit(LocationUpdate.Switched(isOn = false))
        runCurrent()
        assertEquals(TripLogState.TurnedOff, logger.state.value)
        advanceTimeBy(60.seconds)
        assertEquals(TripLogState.TurnedOff, logger.state.value)
        source.emit(LocationUpdate.Switched(isOn = true))
        runCurrent()
        assertEquals(TripLogState.Searching, logger.state.value)
        position(90)
        advanceTimeBy(6.seconds)
        assertEquals(listOf(listOf(1L), listOf(90L)), logged())
    }

    @Test
    fun withoutThePermissionNothingIsAsked() = loggerTest {
        permissions.state = access(PermissionStatus.Denied, PermissionStatus.Denied)
        logger.refreshAccess()
        start()
        assertEquals(TripLogState.NotAllowed, logger.state.value)
        assertFalse(logger.needsLocation.value)
        assertTrue(source.requests.isEmpty())
        permissions.state = access(PermissionStatus.Granted, PermissionStatus.Granted)
        logger.refreshAccess()
        runCurrent()
        assertTrue(logger.needsLocation.value)
        assertEquals(listOf(true), source.requests)
    }

    @Test
    fun approximateIsSaidUntilThePreciseOneIsAllowed() = loggerTest {
        permissions.state = access(PermissionStatus.Granted, PermissionStatus.Denied)
        logger.refreshAccess()
        start()
        position(1, accuracy = 2_000f)
        assertEquals(TripLogState.Approximate, logger.state.value)
        permissions.state = access(PermissionStatus.Granted, PermissionStatus.Granted)
        logger.refreshAccess()
        runCurrent()
        assertEquals(listOf(false, true), source.requests)
        assertEquals(TripLogState.Searching, logger.state.value)
    }

    @Test
    fun theSameAccessDoesNotInterrupt() = loggerTest {
        start()
        logger.refreshAccess()
        runCurrent()
        assertEquals(1, source.requests.size)
    }

    @Test
    fun aFailingPhoneIsAskedAgain() = loggerTest {
        source.error = IllegalStateException("no such provider")
        start()
        assertEquals(1, problems.size)
        assertEquals(TripLogState.Searching, logger.state.value)
        source.error = null
        advanceTimeBy(31.seconds)
        position(40)
        source.fail(IllegalStateException("gone"))
        runCurrent()
        assertEquals(2, problems.size)
        assertEquals(TripLogState.Searching, logger.state.value)
        advanceTimeBy(31.seconds)
        position(75)
        advanceTimeBy(6.seconds)
        assertEquals(listOf(listOf(40L), listOf(75L)), logged())
    }

    @Test
    fun whatCouldNotBeWrittenIsWrittenLater() = loggerTest {
        start()
        position(1)
        advanceTimeBy(6.seconds)
        store.error = IllegalStateException("disk full")
        position(2)
        advanceTimeBy(5.seconds)
        position(3)
        position(40)
        advanceTimeBy(5.seconds)
        assertEquals(listOf(listOf(1L)), logged())
        store.error = null
        advanceTimeBy(5.seconds)
        assertEquals(listOf(listOf(1L, 2L, 3L), listOf(40L)), logged())
    }

    @Test
    fun positionsDuringAFailingWriteKeepTheirPlace() = loggerTest {
        start()
        position(1)
        val gate = CompletableDeferred<Unit>()
        store.appendGate = gate
        store.error = IllegalStateException("disk full")
        advanceTimeBy(6.seconds)
        position(7)
        gate.complete(Unit)
        runCurrent()
        store.error = null
        advanceTimeBy(6.seconds)
        assertEquals(listOf(listOf(1L, 7L)), logged())
    }

    @Test
    fun anErrorEndsOnlyTheLogOfThisTrip() = loggerTest {
        start()
        position(1)
        store.error = Error("no such method")
        advanceTimeBy(6.seconds)
        assertEquals(TripLogState.Unavailable, logger.state.value)
        assertFalse(source.isCollected)
        assertEquals("no such method", problems.last().message)
        session.value = SessionState(Phase.Ready)
        runCurrent()
        assertEquals(TripLogState.Off, logger.state.value)
        store.error = null
        start()
        position(20)
        assertEquals(TripLogState.Logging, logger.state.value)
        advanceTimeBy(6.seconds)
        assertEquals(listOf(listOf(20L)), logged())
    }

    @Test
    fun aPhoneWithoutLocationIsNotAskedAgain() = loggerTest {
        start()
        source.end()
        runCurrent()
        assertEquals(TripLogState.Unavailable, logger.state.value)
        advanceTimeBy(120.seconds)
        assertEquals(1, source.requests.size)
        assertEquals(TripLogState.Unavailable, logger.state.value)
        assertTrue(problems.isEmpty())
    }

    @Test
    fun speedAndAccuracyWithoutSenseAreLeftOut() = loggerTest {
        start()
        position(1, speed = Float.NaN, accuracy = Float.NaN)
        position(2, speed = Float.POSITIVE_INFINITY, accuracy = Float.NEGATIVE_INFINITY)
        position(3, speed = -1f, accuracy = -1f)
        position(4, speed = 5f, accuracy = 0f)
        advanceTimeBy(6.seconds)
        val points = store.logs[TRIP]!!.segments.single()
        assertEquals(listOf(null, null, null, 5f), points.map { it.speed })
        assertEquals(listOf(null, null, null, 0f), points.map { it.accuracy })
        assertEquals(4, Gpx.parse(Gpx.write(TripTrack(listOf(points)))).segments.single().size)
    }

    @Test
    fun aWriteInProgressIsNotRepeatedAtTheEnd() = loggerTest {
        start()
        position(1)
        val gate = CompletableDeferred<Unit>()
        store.appendGate = gate
        advanceTimeBy(6.seconds)
        position(7)
        session.value = SessionState(Phase.Ready)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(listOf(1L, 7L)), logged())
    }

    @Test
    fun nothingLoggedLeavesNoFile() = loggerTest {
        start()
        advanceTimeBy(60.seconds)
        session.value = SessionState(Phase.Ready)
        runCurrent()
        assertNull(logged())
        assertEquals(0, store.appendCount)
    }
}
