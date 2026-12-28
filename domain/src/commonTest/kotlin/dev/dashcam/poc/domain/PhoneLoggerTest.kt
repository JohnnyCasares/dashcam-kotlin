package dev.dashcam.poc.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneLoggerTest {
    private val session = MutableStateFlow(SessionState(Phase.Ready))
    private val settings = MutableStateFlow(AppSettings(logPhone = true))
    private val phone = FakePhoneMonitor()
    private val camera = FakeCameraMonitor()
    private val isAppInFront = MutableStateFlow(true)
    private var locationIntervalMs: Long? = null
    private val cool = MutableStateFlow<CoolState?>(null)
    private val store = FakePhoneLogStore()
    private val problems = mutableListOf<Throwable>()

    private fun loggerTest(block: suspend TestScope.() -> Unit) = runTest {
        PhoneLogger(
            session, settings, isAppInFront, phone, camera, { locationIntervalMs }, cool, store, backgroundScope, problems::add,
        )
        runCurrent()
        block()
    }

    private fun TestScope.record(elapsedMs: Long, sound: Sound = Sound.On, tripId: Long = TRIP) {
        phone.now = elapsedMs
        session.value = SessionState(Phase.Recording(elapsedMs, sound, continuesInBackground = true), currentTripId = tripId)
        runCurrent()
    }

    private fun TestScope.stop(elapsedMs: Long) {
        phone.now = elapsedMs
        session.value = SessionState(Phase.Stopping(StopReason.User, elapsedMs), currentTripId = TRIP)
        runCurrent()
    }

    private fun TestScope.saved() {
        session.value = SessionState(Phase.Ready)
        runCurrent()
    }

    private fun rows(tripId: Long = TRIP) = store.logs[tripId]?.let(PhoneLogCsv::parse).orEmpty()
    private fun events() = rows().map { it.event }

    @Test
    fun aTripThatGoesOnWithAnotherRecordingIsLoggedToTheEnd() = loggerTest {
        record(0)
        stop(0)
        session.value = SessionState(Phase.Starting, currentTripId = TRIP)
        runCurrent()
        record(0)
        record(30_000)
        stop(31_000)
        saved()
        val (start, regular, stop) = Triple(PhoneLogEvent.Start, PhoneLogEvent.Regular, PhoneLogEvent.Stop)
        assertEquals(listOf(start, stop, start, regular, stop), events())
    }

    @Test
    fun thatTheFrontCameraIsLeftOutIsLoggedOnce() = loggerTest {
        record(0)
        record(29_000)
        session.value = SessionState(Phase.Starting, currentTripId = TRIP, restart = Restart.VeryHot)
        runCurrent()
        val rearOnly = SessionState(
            Phase.Recording(200, Sound.On, continuesInBackground = true),
            currentTripId = TRIP,
            isFrontCameraOff = true,
        )
        session.value = rearOnly
        runCurrent()
        session.value = rearOnly.copy(phase = Phase.Recording(31_000, Sound.On, continuesInBackground = true))
        runCurrent()
        stop(32_000)
        saved()
        val expected = listOf(
            PhoneLogEvent.Start,
            PhoneLogEvent.Stop,
            PhoneLogEvent.Start,
            PhoneLogEvent.RearOnly,
            PhoneLogEvent.Regular,
            PhoneLogEvent.Stop,
        )
        assertEquals(expected, events())
        assertEquals(listOf(0L, 29_000, 200, 200, 31_000, 32_000), rows().map { it.recordedMs })
    }

    @Test
    fun writesARowAtTheStartEveryThirtySecondsAndAtTheEnd() = loggerTest {
        session.value = SessionState(Phase.Starting, currentTripId = TRIP)
        runCurrent()
        assertTrue(rows().isEmpty())
        for (elapsedMs in 0L..70_000L step 500) record(elapsedMs)
        stop(70_200)
        saved()
        assertEquals(listOf(PhoneLogEvent.Start, PhoneLogEvent.Regular, PhoneLogEvent.Regular, PhoneLogEvent.Stop), events())
        assertEquals(listOf(0L, 30_000, 60_000, 70_200), rows().map { it.recordedMs })
        assertEquals(4, phone.readCount, "The phone is asked for nothing in between")
        assertEquals(0, phone.listeners)
    }

    @Test
    fun tellsWhetherTheImpactTestWasOn() = loggerTest {
        record(0)
        settings.value = settings.value.copy(testsImpacts = true)
        record(30_000)
        stop(31_000)
        assertEquals(listOf(false, true, true), rows().map { it.testsImpacts })
        assertEquals(true, rows().summary()?.testedImpacts)
        assertEquals(false, rows().take(1).summary()?.testedImpacts)
    }

    @Test
    fun doesNothingUnlessWanted() = loggerTest {
        settings.value = AppSettings()
        record(0)
        record(40_000)
        phone.report(PhoneLogEvent.ScreenOff)
        stop(41_000)
        saved()
        assertEquals(0, phone.readCount)
        assertEquals(0, phone.listeners)
        assertTrue(store.logs.isEmpty())
    }

    @Test
    fun whatHappensInBetweenGetsItsOwnRow() = loggerTest {
        record(0)
        phone.figures = phone.figures.copy(isScreenOn = false, heat = HeatStatus.Moderate)
        for (event in listOf(PhoneLogEvent.ScreenOff, PhoneLogEvent.ChargerOn, PhoneLogEvent.Heat)) {
            phone.report(event)
            runCurrent()
        }
        assertEquals(listOf(PhoneLogEvent.Start, PhoneLogEvent.ScreenOff, PhoneLogEvent.ChargerOn, PhoneLogEvent.Heat), events())
        assertEquals(phone.figures, rows().last().phone)
    }

    @Test
    fun theLastClipIsLoggedAlthoughItComesAfterTheEnd() = loggerTest {
        record(0)
        camera.finishedClips.tryEmit(clipFigures(1))
        camera.finishedClips.tryEmit(clipFigures(7, tripId = 99))
        runCurrent()
        phone.gate = CompletableDeferred()
        stop(61_000)
        camera.finishedClips.tryEmit(clipFigures(2))
        runCurrent()
        saved()
        phone.gate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(PhoneLogEvent.Start, PhoneLogEvent.Clip, PhoneLogEvent.Stop, PhoneLogEvent.Clip), events())
        assertEquals(listOf(1, 2), rows().mapNotNull { it.clip?.number })
        assertEquals(61_000, rows().last().recordedMs)
        assertEquals(0, phone.listeners)
    }

    @Test
    fun canBeTurnedOnAndOffMidway() = loggerTest {
        settings.value = AppSettings()
        record(0)
        // For the next recording, so not what this one is like.
        settings.value = AppSettings(videoQuality = VideoQuality.SpaceSaver, logPhone = true)
        record(10_000)
        record(20_000)
        settings.value = AppSettings()
        runCurrent()
        assertEquals(0, phone.listeners)
        record(50_000)
        settings.value = AppSettings(logPhone = true)
        record(51_000)
        stop(52_000)
        assertEquals(listOf(PhoneLogEvent.Start, PhoneLogEvent.Start, PhoneLogEvent.Stop), events())
        assertTrue("quality high" in store.logs.getValue(TRIP))
    }

    @Test
    fun saysHowItIsRecorded() = loggerTest {
        record(0)
        settings.value = settings.value.copy(logTrips = true)
        record(30_000, Sound.Muted)
        assertEquals(listOf(Sound.On, Sound.Muted), rows().map { it.sound })
        assertEquals(listOf(false, true), rows().map { it.logsTrip })
    }

    @Test
    fun leavingTheAppAndComingBackGetRowsOfTheirOwn() = loggerTest {
        record(0)
        isAppInFront.value = false
        camera.figures = CameraFigures(PreviewUse.Hidden, pictures = 300)
        runCurrent()
        record(30_000)
        isAppInFront.value = true
        runCurrent()
        val expected = listOf(PhoneLogEvent.Start, PhoneLogEvent.AppBehind, PhoneLogEvent.Regular, PhoneLogEvent.AppFront)
        assertEquals(expected, events())
        assertEquals(listOf<Boolean?>(true, false, false, true), rows().map { it.isAppInFront })
        stop(31_000)
        saved()
        isAppInFront.value = false
        runCurrent()
        assertEquals(5, rows().size)
    }

    @Test
    fun everyChangeOfTheLevelGetsARowOfItsOwn() = loggerTest {
        cool.value = CoolState()
        record(0)
        for (state in listOf(CoolState(CoolLevel.Warm, CoolReason.Battery), CoolState(CoolLevel.Hot, CoolReason.Status))) {
            cool.value = state
            runCurrent()
        }
        stop(1_000)
        // The end of the recording is no change.
        cool.value = null
        saved()
        assertEquals(listOf(PhoneLogEvent.Start, PhoneLogEvent.Cool, PhoneLogEvent.Cool, PhoneLogEvent.Stop), events())
        assertEquals(listOf<Int?>(0, 1, 2, 2), rows().map { it.cool?.level?.number })
        assertEquals(CoolReason.Status, rows().last().cool?.reason)
    }

    @Test
    fun aRowTellsWhatWasTrueWhenItWasAskedFor() = loggerTest {
        phone.gate = CompletableDeferred()
        camera.figures = CameraFigures(PreviewUse.Drawn, pictures = 10, wantedPicturesPerSecond = 15)
        record(0)
        isAppInFront.value = false
        camera.figures = CameraFigures(PreviewUse.Hidden, pictures = 20)
        runCurrent()
        phone.gate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(PhoneLogEvent.Start, PhoneLogEvent.AppBehind), events())
        assertEquals(listOf<Boolean?>(true, false), rows().map { it.isAppInFront })
        assertEquals(CameraFigures(PreviewUse.Drawn, pictures = 10, wantedPicturesPerSecond = 15), rows().first().camera)
        assertEquals(CameraFigures(PreviewUse.Hidden, pictures = 20), rows().last().camera)
    }

    @Test
    fun saysHowOftenTheLocationIsAskedFor() = loggerTest {
        record(0)
        locationIntervalMs = 1_000
        record(30_000)
        assertEquals(listOf(null, 1_000L), rows().map { it.locationIntervalMs })
        assertTrue("# Sizes: video 1920x1080, preview 1280x720\n" in store.logs.getValue(TRIP))
    }

    @Test
    fun anErrorOfThePhoneCostsOneRow() = loggerTest {
        record(0)
        phone.error = IllegalStateException("no answer")
        record(30_000)
        phone.error = null
        record(60_000)
        assertEquals(listOf(0L, 60_000), rows().map { it.recordedMs })
        assertEquals(1, problems.size)
    }

    @Test
    fun whatCannotBeWrittenIsWrittenWithTheNextRow() = loggerTest {
        record(0)
        store.error = IllegalStateException("full")
        record(30_000)
        record(60_000)
        store.error = null
        record(90_000)
        assertEquals(listOf(0L, 30_000, 60_000, 90_000), rows().map { it.recordedMs })
        assertEquals(2, problems.size)
    }

    @Test
    fun aSeriousErrorEndsOnlyThisLog() = loggerTest {
        record(0)
        phone.error = NoSuchMethodError("missing")
        record(30_000)
        phone.error = null
        record(60_000)
        assertEquals(1, rows().size)
        assertEquals(1, problems.size)
        saved()
        record(0, tripId = 2)
        assertEquals(1, rows(tripId = 2).size)
    }

    @Test
    fun theNextTripHasALogOfItsOwn() = loggerTest {
        record(0)
        stop(1_000)
        saved()
        record(0, tripId = 2)
        assertEquals(2, rows().size)
        assertEquals(1, rows(tripId = 2).size)
        assertNull(rows(tripId = 2).single().clip)
    }
}
