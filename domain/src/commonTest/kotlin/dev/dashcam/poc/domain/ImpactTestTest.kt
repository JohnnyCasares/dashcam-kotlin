package dev.dashcam.poc.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.PI
import kotlin.math.cos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The jolts are made up, as in [ImpactDetectorTest]: what the rule does with them is tested there. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImpactTestTest {
    private val session = MutableStateFlow(SessionState(Phase.Ready))
    private val settings = MutableStateFlow(AppSettings(testsImpacts = true))
    private var source = FakeAccelerationSource()
    private val store = FakeImpactLogStore()
    private val totals = FakeImpactTotals()
    private val phone = FakePhoneMonitor()
    private var free = 10_000L
    private val problems = mutableListOf<Throwable>()

    private fun impactTest(block: suspend TestScope.() -> Unit) = runTest {
        ImpactTest(
            session, settings, source, store, totals, phone, { free }, minFreeBytes = 1_000, backgroundScope,
            StandardTestDispatcher(testScheduler), problems::add,
        )
        runCurrent()
        block()
    }

    private fun TestScope.show(state: SessionState) {
        session.value = state
        runCurrent()
    }

    private fun TestScope.record(tripId: Long = TRIP) =
        show(SessionState(Phase.Recording(0, Sound.On, continuesInBackground = true), currentTripId = tripId))

    private fun TestScope.stop() = show(SessionState(Phase.Stopping(StopReason.User, 0), currentTripId = TRIP))

    private class Jolt(val atMs: Int, val kmh: Double)

    private fun impact(atMs: Int) = Jolt(atMs, 20.0)
    private fun nearImpact(atMs: Int) = Jolt(atMs, 6.0)

    /** A phone that lies still, except for these jolts of a tenth of a second. */
    private fun values(ms: IntRange, vararg jolts: Jolt, stepMs: Int = 10): List<Acceleration> = ms.step(stepMs).map { now ->
        val jolt = jolts.find { now - it.atMs in 0 until JOLT_MS }
        val force = jolt?.let { PhoneMotion.peakOf(it.kmh, JOLT_MS) * (1 - cos(2 * PI * (now - it.atMs) / JOLT_MS)) / 2 } ?: 0.0
        Acceleration(now * 1_000_000L, force.toFloat(), 0f, 1f)
    }

    private fun TestScope.feel(values: List<Acceleration>) {
        source.send(values)
        runCurrent()
    }

    private fun rows(tripId: Long = TRIP) = store.logs[tripId]?.let(ImpactLogCsv::parse).orEmpty()
    private fun rows(event: ImpactLogEvent) = rows().filter { it.event == event }
    private fun valueLines(tripId: Long = TRIP) = store.logs[tripId].orEmpty().lines().filter { it.startsWith("value,") }

    @Test
    fun aReactionIsNotedWithTheValuesAroundIt() = impactTest {
        record()
        feel(values(0..12_900, impact(10_000)))
        assertTrue(rows(ImpactLogEvent.Reaction).isEmpty(), "Its last values are missing")
        feel(values(12_910..20_000))
        val reaction = rows(ImpactLogEvent.Reaction).single()
        assertTrue(reaction.timeMs - TRIP in 10_000..10_150, "${reaction.timeMs - TRIP}")
        val figures = checkNotNull(reaction.figures)
        assertEquals(20f, figures.changeOfSpeed, 0.3f)
        assertEquals(11.3f, figures.highest, 0.2f)
        assertEquals(1, reaction.counts.reactions)
        val times = valueLines().map { it.split(',')[1].toInt() }
        assertEquals((-5_000..3_000 step 10).toList(), times)
        assertTrue(valueLines().first().endsWith(",0.000,0.000,1.000"))
        assertEquals(ImpactTotals(0, reactions = 1), totals.totals.value)
        stop()
        assertEquals(ImpactTotals(20_000, reactions = 1), totals.totals.value)
        assertEquals(ImpactCounts(20_000, values = 2_001, longestGapMs = 10, reactions = 1), rows().last().counts)
        assertEquals(listOf(ImpactLogEvent.Start, ImpactLogEvent.Reaction, ImpactLogEvent.End), rows().map { it.event })
        assertEquals(0, source.listeners)
    }

    @Test
    fun itOnlyListensWhileATripIsRecordedAndOnlyIfWanted() = impactTest {
        assertEquals(0, source.listeners)
        settings.value = AppSettings()
        record()
        assertEquals(0, source.listeners)
        stop()
        assertTrue(store.logs.isEmpty())
        settings.value = AppSettings(testsImpacts = true)
        show(SessionState(Phase.Starting, currentTripId = TRIP))
        assertEquals(0, source.listeners)
        record()
        assertEquals(1, source.listeners)
        show(SessionState(Phase.Starting, currentTripId = TRIP, restart = Restart.VeryHot))
        assertEquals(1, source.listeners, "The car goes on")
        record()
        stop()
        assertEquals(0, source.listeners)
        assertEquals(listOf(ImpactLogEvent.Start, ImpactLogEvent.End), rows().map { it.event })
    }

    @Test
    fun turnedOffAndOnDuringARecordingItCountsOn() = impactTest {
        record()
        feel(values(0..20_000, impact(10_000)))
        settings.value = AppSettings()
        runCurrent()
        assertEquals(0, source.listeners)
        settings.value = AppSettings(testsImpacts = true)
        runCurrent()
        feel(values(60_000..80_000, impact(70_000)))
        stop()
        assertEquals(ImpactCounts(40_000, values = 4_002, longestGapMs = 10, reactions = 2), rows().last().counts)
        assertEquals(ImpactTotals(40_000, 2), totals.totals.value)
        record(tripId = TRIP + 1)
        assertEquals(ImpactCounts(), rows(TRIP + 1).single().counts, "Another trip begins anew")
    }

    @Test
    fun twoReactionsWithinTheSameSecondsBothHaveTheirValues() = impactTest {
        record()
        feel(values(0..20_000, impact(10_000), impact(12_000)))
        assertEquals(2, rows(ImpactLogEvent.Reaction).size)
        assertEquals(2 * 801, valueLines().size)
    }

    @Test
    fun aReactionShortlyBeforeTheEndIsWritten() = impactTest {
        record()
        feel(values(0..11_000, impact(10_000)))
        stop()
        assertEquals(1, rows(ImpactLogEvent.Reaction).size)
        assertTrue(valueLines().size in 580..600, "${valueLines().size}")
        assertEquals(ImpactLogEvent.End, rows().last().event)
    }

    @Test
    fun valuesInPacketsLateOrMissingDoNotMatter() = impactTest {
        val all = values(0..20_000, impact(10_000))
        record()
        all.chunked(50).forEach { feel(it) }
        feel(all.takeLast(3))
        feel(listOf(Acceleration(20_010 * 1_000_000L, Float.NaN, 0f, 1f)))
        feel(values(21_000..30_000))
        stop()
        assertEquals(1, rows(ImpactLogEvent.Reaction).size)
        // Nobody knows what happened in the second without values.
        assertEquals(ImpactCounts(29_000, values = 2_902, longestGapMs = 1_000, reactions = 1), rows().last().counts)
    }

    @Test
    fun aFasterSensorIsNoProblem() = impactTest {
        record()
        feel(values(0..20_000, impact(10_000), stepMs = 2))
        assertEquals(1, rows(ImpactLogEvent.Reaction).size)
        val times = valueLines().map { it.split(',')[1].toInt() }
        assertEquals(3_000, times.last())
        assertTrue(times.first() < 0)
        assertEquals(1_700, times.size)
    }

    @Test
    fun whatIsNearlyAnImpactHasALineWithoutValues() = impactTest {
        record()
        feel(values(0..60_000, nearImpact(10_000), nearImpact(20_000), nearImpact(45_000), Jolt(50_000, kmh = 2.0)))
        stop()
        val near = rows(ImpactLogEvent.Nearly)
        assertEquals(listOf(10, 45), near.map { ((it.timeMs - TRIP) / 1_000).toInt() }, "At most one in 30 seconds")
        assertEquals(6f, checkNotNull(near.first().figures).changeOfSpeed, 0.3f)
        assertEquals(3, rows().last().counts.nearly)
        assertTrue(valueLines().isEmpty())
        assertEquals(0, totals.totals.value.reactions)
    }

    @Test
    fun onlyThreeHundredOfThemHaveALine() = impactTest {
        record()
        for (i in 0 until 310) feel(values(i * 31_000 until (i + 1) * 31_000, nearImpact(i * 31_000 + 10_000)))
        stop()
        assertEquals(300, rows(ImpactLogEvent.Nearly).size)
        assertEquals(310, rows().last().counts.nearly)
    }

    @Test
    fun onlyFiftyReactionsHaveValues() = impactTest {
        record()
        for (i in 0 until 52) feel(values(i * 10_000 until (i + 1) * 10_000, impact(i * 10_000 + 6_000)))
        stop()
        assertEquals(52, rows(ImpactLogEvent.Reaction).size)
        assertEquals(52, totals.totals.value.reactions)
        val afterThe50th = store.logs.getValue(TRIP).lines().dropWhile { ",50,0," !in it }.drop(1).filter { !it.startsWith("value,") }
        assertEquals(listOf("reaction", "reaction", "end"), afterThe50th.filter { it.isNotEmpty() }.map { it.split(',')[1] })
        assertTrue(store.logs.getValue(TRIP).trimEnd().lines().takeLast(3).none { it.startsWith("value,") })
    }

    @Test
    fun onlyAThousandReactionsHaveALine() = impactTest {
        record()
        for (i in 0 until 1_003) feel(values(i * 4_000 until (i + 1) * 4_000, impact(i * 4_000 + 3_000)))
        stop()
        assertEquals(1_000, rows(ImpactLogEvent.Reaction).size)
        assertEquals(1_003, rows().last().counts.reactions)
        assertEquals(1_003, totals.totals.value.reactions)
        assertTrue("the first 1000 in a recording have a line" in store.logs.getValue(TRIP))
    }

    @Test
    fun allLogsTogetherHaveALimit() = impactTest {
        store.otherBytes = ImpactTest.MAX_BYTES
        record()
        feel(values(0..20_000, impact(10_000)))
        assertEquals(1, rows(ImpactLogEvent.Reaction).size)
        assertTrue(valueLines().isEmpty())
    }

    @Test
    fun nothingIsWrittenIfTheVideosNeedTheSpace() = impactTest {
        free = 999
        record()
        feel(values(0..20_000, impact(10_000)))
        assertTrue(store.logs.isEmpty())
        free = 1_000
        stop()
        assertEquals(listOf(ImpactLogEvent.End), rows().map { it.event })
        assertEquals(1, rows().single().counts.reactions)
        assertTrue(problems.isEmpty())
    }

    @Test
    fun whatCouldNotBeWrittenComesWithTheNextLine() = impactTest {
        record()
        store.error = IllegalStateException("full")
        feel(values(0..20_000, impact(10_000)))
        assertEquals(1, problems.size)
        assertEquals(1, source.listeners)
        store.error = null
        feel(values(20_010..40_000, impact(30_000)))
        assertEquals(2, rows(ImpactLogEvent.Reaction).size)
        assertEquals(2 * 801, valueLines().size)
    }

    @Test
    fun aSensorThatFailsIsLoggedAndTheNextTripTriesAgain() = impactTest {
        record()
        feel(values(0..20_000))
        source.fail(IllegalStateException("gone"))
        runCurrent()
        assertEquals(listOf(ImpactLogEvent.Start, ImpactLogEvent.Failed, ImpactLogEvent.End), rows().map { it.event })
        assertEquals(1, problems.size)
        stop()
        assertEquals(3, rows().size)
        source.error = IllegalStateException("not now")
        record(tripId = TRIP + 1)
        assertEquals(ImpactLogEvent.Failed, rows(TRIP + 1)[1].event)
        stop()
        source.error = null
        record(tripId = TRIP + 2)
        assertEquals(1, source.listeners)
    }

    @Test
    fun aPhoneWithoutASensorHasNoLog() {
        source = FakeAccelerationSource(sensor = null)
        impactTest {
            record()
            assertEquals(0, source.listeners)
            assertTrue(store.logs.isEmpty())
        }
    }

    @Test
    fun howLongItListenedIsWrittenEveryTenMinutes() = impactTest {
        record()
        feel(values(0..1_500_000))
        assertEquals(listOf(600_000L, 1_200_000L), rows(ImpactLogEvent.Listened).map { it.counts.listenedMs })
        assertEquals(1_200_000, totals.totals.value.listenedMs, "Also if the app is ended now")
        stop()
        assertEquals(1_500_000, totals.totals.value.listenedMs)
        store.delete(TRIP)
        assertEquals(1_500_000, totals.totals.value.listenedMs, "They outlive the logs")
    }

    @Test
    fun theFileSaysThatItIsATestAndHasNoPosition() = impactTest {
        record()
        feel(values(0..20_000, impact(10_000)))
        stop()
        val log = store.logs.getValue(TRIP)
        assertTrue(log.startsWith("# Colmena 6.2: impact test of one recording. Only a test: it called no help and protected no video.\n"))
        assertTrue("# Sensor: Test sensor, up to 16.0 g on each axis, asked for 100 values per second\n" in log)
        val columns = log.lines().first { !it.startsWith('#') }
        assertEquals(
            "time,event,listened_ms,values,longest_gap_ms,reactions,nearly,highest_g,change_km_h,strong_ms",
            columns,
        )
        assertFalse(Regex("lat|lon|position|street", RegexOption.IGNORE_CASE).containsMatchIn(log.substringAfter(columns)))
    }

    @Test
    fun aLineThatWasCutOffOrChangedIsLeftOut() {
        val rows = listOf(
            ImpactLogRow(TRIP, ImpactLogEvent.Start, ImpactCounts()),
            ImpactLogRow(TRIP + 5, ImpactLogEvent.Reaction, ImpactCounts(1, 2, 3, 4, 5), ImpactFigures(11.25f, 20.5f, 70)),
        )
        val csv = ImpactLogCsv.head(phone.description, AccelerationSensor("A,\nB", 8f)) + rows.joinToString("") { ImpactLogCsv.row(it) }
        assertEquals(rows, ImpactLogCsv.parse(csv + "value,0,1,2,3\n"))
        assertEquals(rows, ImpactLogCsv.parse(csv + "2026-12-27T10:00:00Z,reaction,1,2\n"))
        assertEquals(rows, ImpactLogCsv.parse(csv + "2026-12-27T10:00:00Z,later,1,2,3,4,5,,,\n"))
        assertNull(ImpactLogCsv.parse("").firstOrNull())
    }

    private companion object {
        const val JOLT_MS = 100
    }
}
