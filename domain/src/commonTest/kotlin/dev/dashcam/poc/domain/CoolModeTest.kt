package dev.dashcam.poc.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoolModeTest {
    private var mode = CoolMode()
    private var nowMs = 0L

    /** A new reading, [afterSeconds] after the one before. */
    private fun read(
        status: HeatStatus? = null,
        headroom: Float? = null,
        battery: Float? = null,
        afterSeconds: Int = 15,
    ): Int {
        nowMs += afterSeconds * 1_000L
        return mode.next(HeatReading(nowMs, status, headroom?.let(::now), battery?.let(::now))).level.number
    }

    private fun now(value: Float) = Measurement(value, nowMs)

    /** [mode] has had its first reading, a cool one. */
    private fun afterACoolReading(new: CoolMode = CoolMode()) {
        mode = new
        read(HeatStatus.None, headroom = 0.5f, battery = 30f)
        // Long enough for the battery to count without headroom.
        nowMs += 300_000
    }

    private fun levels(vararg numbers: Int) = numbers.toList()

    @Test
    fun aStatusCountsAtOnce() {
        val expected = mapOf(
            HeatStatus.None to 0,
            HeatStatus.Light to 1,
            HeatStatus.Moderate to 2,
            HeatStatus.Severe to 3,
            HeatStatus.Critical to 3,
            HeatStatus.Emergency to 3,
            HeatStatus.Shutdown to 3,
        )
        for ((status, level) in expected) {
            mode = CoolMode()
            assertEquals(level, read(status), "$status")
        }
        assertEquals(CoolReason.Status, mode.state.reason)
    }

    @Test
    fun itTellsAtOnceThatThePhoneIsCoolerThanTheLevel() {
        read(HeatStatus.Severe)
        assertEquals(CoolState(CoolLevel.VeryHot, CoolReason.Status), mode.state)
        read(HeatStatus.Moderate)
        assertEquals(CoolState(CoolLevel.VeryHot, CoolReason.Status, isReached = false), mode.state)
        read(HeatStatus.Severe)
        assertEquals(CoolState(CoolLevel.VeryHot, CoolReason.Status), mode.state)
        repeat(2) { read(HeatStatus.None, afterSeconds = 300) }
        assertEquals(CoolState(CoolLevel.Hot, CoolReason.Status, isReached = false), mode.state)
        repeat(2) { read(HeatStatus.None, afterSeconds = 300) }
        assertEquals(CoolState(), mode.state)
    }

    /** Too warm for the level to begin to fall, but no longer as hot as it says. */
    @Test
    fun aLittleBelowTheLimitIsNoLongerReached() {
        repeat(2) { read(headroom = 1f) }
        assertEquals(CoolState(CoolLevel.VeryHot, CoolReason.Headroom), mode.state)
        repeat(100) { read(headroom = 0.96f) }
        assertEquals(CoolState(CoolLevel.VeryHot, CoolReason.Headroom, isReached = false), mode.state)
        read(headroom = 1f)
        assertTrue(mode.state.isReached)
        nowMs += 300_000
        read()
        assertEquals(CoolState(CoolLevel.VeryHot, CoolReason.Headroom, isReached = false), mode.state, "Nothing is known")
    }

    /** The next recording is to begin by it. */
    @Test
    fun theFirstReadingCountsAlone() {
        assertEquals(2, read(HeatStatus.None, battery = 43f))
        mode = CoolMode()
        assertEquals(1, read(HeatStatus.None, headroom = 0.86f, battery = 46f))
        mode = CoolMode()
        assertEquals(levels(0, 0, 2), listOf(42f - 3, 44f, 44f).map { read(HeatStatus.None, battery = it) })
        mode = CoolMode()
        assertEquals(0, read(), "It tells nothing")
        assertEquals(0, read(battery = 44f))
    }

    @Test
    fun aNumberCountsWhenTheNextOneConfirmsIt() {
        assertEquals(levels(0, 0, 1), listOf(39.9f, 40f, 40f).map { read(battery = it) })
        assertEquals(levels(1, 2, 2, 3), listOf(43f, 43.1f, 45f, 46f).map { read(battery = it) })
        assertEquals(CoolReason.Battery, mode.state.reason)
        afterACoolReading()
        assertEquals(levels(0, 1, 1, 2, 2, 3), listOf(0.85f, 0.85f, 0.95f, 0.96f, 1f, 1f).map { read(headroom = it) })
        assertEquals(CoolReason.Headroom, mode.state.reason)
    }

    @Test
    fun aSingleHighNumberIsNothing() {
        assertEquals(levels(0, 0, 0, 0), listOf(35f, 48f, 35f, 48f).map { read(battery = it) })
    }

    @Test
    fun anAnswerThatIsOnlyRepeatedConfirmsNothing() {
        afterACoolReading()
        val hot = now(44f)
        assertEquals(CoolLevel.Normal, mode.next(HeatReading(nowMs, battery = hot)).level)
        assertEquals(CoolLevel.Normal, mode.next(HeatReading(nowMs + 5_000, battery = hot)).level)
        nowMs += 10_000
        assertEquals(CoolLevel.Hot, mode.next(HeatReading(nowMs, battery = now(44f))).level)
    }

    @Test
    fun theHighestReadingCounts() {
        afterACoolReading()
        assertEquals(1, read(HeatStatus.Light, headroom = 0.96f))
        assertEquals(CoolReason.Status, mode.state.reason)
        assertEquals(2, read(HeatStatus.Light, headroom = 0.96f))
        assertEquals(CoolReason.Headroom, mode.state.reason)
        assertEquals(3, read(HeatStatus.Severe, headroom = 0.96f))
        assertEquals(CoolReason.Status, mode.state.reason)
    }

    @Test
    fun theBatteryCountsOnlyWithoutHeadroom() {
        repeat(3) { assertEquals(0, read(HeatStatus.None, headroom = 0.5f, battery = 46f)) }
        afterACoolReading()
        // What phones answer that do not know it.
        read(HeatStatus.None, headroom = 0f, battery = 46f)
        assertEquals(3, read(HeatStatus.None, headroom = 0f, battery = 46f))
        assertEquals(CoolReason.Battery, mode.state.reason)
    }

    @Test
    fun aMissingNumberChangesNothing() {
        repeat(2) { read(HeatStatus.None, headroom = 0.96f, battery = 46f) }
        assertEquals(2, mode.state.level.number)
        // Four minutes without headroom.
        repeat(16) { assertEquals(2, read(HeatStatus.None, battery = 46f)) }
        assertEquals(2, read(HeatStatus.None, headroom = 0.96f, battery = 46f))
        repeat(200) { assertEquals(2, read()) }
    }

    @Test
    fun afterFiveMinutesWithoutHeadroomTheBatteryCountsAgain() {
        repeat(2) { read(headroom = 0.5f, battery = 44f) }
        assertEquals(0, mode.state.level.number)
        assertEquals(0, read(battery = 44f, afterSeconds = 299))
        assertEquals(2, read(battery = 44f, afterSeconds = 1))
        assertEquals(CoolReason.Battery, mode.state.reason)
    }

    @Test
    fun goesDownOneLevelAtATimeAndSlowly() {
        repeat(2) { read(battery = 45f) }
        assertEquals(3, mode.state.level.number)
        val start = nowMs
        val changes = mutableListOf<Pair<Long, Int>>()
        repeat(80) {
            val before = mode.state.level.number
            val after = read(battery = 30f)
            if (after != before) changes += (nowMs - start) / 1_000 to after
        }
        // Five minutes from the first cool reading on, and then five for every other level.
        assertEquals(listOf(315L to 2, 615L to 1, 915L to 0), changes)
        assertNull(mode.state.reason)
    }

    @Test
    fun onlyClearlyBelowTheLimitCountsAsCooler() {
        repeat(2) { read(battery = 43f) }
        repeat(100) { assertEquals(2, read(battery = 41.1f)) }
        repeat(20) { assertEquals(2, read(battery = 41f)) }
        assertEquals(1, read(battery = 41f))
        mode = CoolMode()
        repeat(2) { read(headroom = 0.95f) }
        repeat(100) { assertEquals(2, read(headroom = 0.91f)) }
        repeat(20) { assertEquals(2, read(headroom = 0.89f)) }
        assertEquals(1, read(headroom = 0.89f))
    }

    @Test
    fun oneWarmReadingStartsTheWaitingAgain() {
        read(HeatStatus.Moderate)
        repeat(19) { assertEquals(2, read(HeatStatus.Light)) }
        read(HeatStatus.Moderate)
        repeat(20) { assertEquals(2, read(HeatStatus.Light)) }
        assertEquals(1, read(HeatStatus.Light))
    }

    /** Test 131 of the plan: ten minutes around a limit. */
    @Test
    fun aroundALimitItDoesNotFlicker() {
        afterACoolReading()
        val seen = (0 until 40).map { i -> read(HeatStatus.None, battery = 43f + if (i % 3 == 0) -0.8f else 0.7f) }
        assertEquals(levels(0, 1, 2), seen.distinct())
        assertEquals(seen.sorted(), seen)
    }

    @Test
    fun aPhoneThatTellsNothingStaysAtNormal() {
        repeat(50) { assertEquals(0, read()) }
        assertEquals(CoolState(), mode.state)
    }

    @Test
    fun thePhonesOwnLimitsReplaceOurs() {
        afterACoolReading(
            CoolMode(headroomLimits = mapOf(HeatStatus.Light to 0.6f, HeatStatus.Moderate to 0.7f, HeatStatus.Shutdown to 2f)),
        )
        assertEquals(levels(0, 1, 1, 2, 2), listOf(0.61f, 0.65f, 0.72f, 0.72f, 0.99f).map { read(headroom = it) })
        repeat(2) { read(headroom = 1f) }
        assertEquals(3, mode.state.level.number)
    }

    @Test
    fun storedKeysNeverChange() {
        assertEquals(listOf(0, 1, 2, 3), CoolLevel.entries.map { it.number })
        assertEquals(listOf("status", "headroom", "battery"), CoolReason.entries.map { it.key })
    }
}
