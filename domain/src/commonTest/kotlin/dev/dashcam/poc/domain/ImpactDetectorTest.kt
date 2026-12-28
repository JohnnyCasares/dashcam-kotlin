package dev.dashcam.poc.domain

import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * All signals here are made up, see [PhoneMotion]. The severe crashes have the height and the change of speed of public
 * crash tests. What is missed and what is a false alarm is tested too, so that a change of the rule shows in it.
 */
class ImpactDetectorTest {
    private val forward = Vector.Forward
    private val backward = Vector.Forward * -1.0
    private val left = Vector.Left
    private val up = Vector.Up
    private val down = Vector.Up * -1.0

    private fun detect(values: List<Measured>, detector: ImpactDetector = ImpactDetector()): List<Long> =
        values.filter { detector.addAcceleration(it.timeNs, it.x, it.y, it.z) }.map { it.timeNs / 1_000_000 }

    /** In how many of 100 positions of the phone an impact is noticed, by a sensor that ends at [range] g. */
    private fun PhoneMotion.noticed(range: Double = 16.0): Int {
        val random = Random(1)
        return (1..100).count { detect(measured(Turn.any(random), range, offsetMs = random.nextInt(10))).isNotEmpty() }
    }

    private fun assertNoticed(expected: Int, name: String, motion: PhoneMotion) {
        for (range in RANGES) assertEquals(expected, motion.noticed(range), "$name, sensor up to $range g")
    }

    // What has to be found

    private class CrashTest(val number: Int, val peak: Double, val kmh: Double) {
        val lengthMs = (2 * kmh / 3.6 / 9.80665 / peak * 1_000).toInt()
    }

    private val crashTests = listOf(CrashTest(10_000, 34.0, 64.0), CrashTest(5_366, 20.5, 43.0), CrashTest(6_284, 14.5, 38.5))

    @Test
    fun severeCrashesAreFoundInEveryPosition() {
        for (test in crashTests) {
            for (direction in listOf(forward, backward, left, up, down)) {
                assertNoticed(100, "like ${test.number} to $direction", PhoneMotion().hit(direction, test.kmh, test.lengthMs))
            }
        }
    }

    @Test
    fun severeCrashesAreFoundInAHolderThatGives() {
        for (test in crashTests) {
            for (hertz in listOf(1.0, 3.0, 8.0, 20.0)) {
                val motion = PhoneMotion().hit(forward, test.kmh, test.lengthMs).inHolder(hertz, damping = 0.3)
                assertNoticed(100, "like ${test.number}, holder $hertz Hz", motion)
            }
        }
    }

    @Test
    fun severeCrashesAreFoundOnARoadWithoutAnyQuiet() {
        val road = PhoneMotion(roughness = 1.2)
        assertNoticed(0, "the road alone", road)
        assertNoticed(100, "crash", road.hit(forward, 43.0, 118))
    }

    @Test
    fun weakerHitsAreFoundFromAboutTenKilometresAnHour() {
        fun level(kmh: Int, lengthMs: Int) = PhoneMotion().hit(forward, kmh.toDouble(), lengthMs)
        for (lengthMs in listOf(100, 150, 200)) {
            assertNoticed(0, "7 km/h in $lengthMs ms", level(7, lengthMs))
            assertNoticed(100, "10 km/h in $lengthMs ms", level(10, lengthMs))
        }
        assertNoticed(0, "10 km/h in 300 ms", level(10, 300))
        assertNoticed(100, "11 km/h in 300 ms", level(11, 300))
    }

    @Test
    fun aForceThatTakesWeightOffIsFoundLater() {
        assertNoticed(100, "11 km/h in 150 ms", PhoneMotion().hit(down, 11.0, 150))
        assertNoticed(0, "17 km/h in 300 ms", PhoneMotion().hit(down, 17.0, 300))
        assertNoticed(100, "19 km/h in 300 ms", PhoneMotion().hit(down, 19.0, 300))
    }

    // What is missed

    @Test
    fun aShortHitIsMissedInSomePositionsIfTheSensorEndsAtFour() {
        fun hit(kmh: Double) = PhoneMotion().hit(forward, kmh, 60)
        for ((kmh, noticed) in listOf(10.0 to 10..40, 20.0 to 75..95, 40.0 to 90..99)) {
            assertEquals(100, hit(kmh).noticed(range = 8.0), "$kmh km/h, up to 8 g")
            assertTrue(hit(kmh).noticed(range = 4.0) in noticed, "$kmh km/h, up to 4 g")
        }
    }

    @Test
    fun aCrashRightAfterAMomentWithoutWeightIsMissed() {
        for (test in crashTests) {
            assertNoticed(0, "like ${test.number}", PhoneMotion().fall(200, atMs = -300).hit(forward, test.kmh, test.lengthMs))
        }
    }

    @Test
    fun aParkingBumpIsMissed() {
        assertNoticed(0, "5 km/h", PhoneMotion().hit(forward, 5.0, 100))
    }

    @Test
    fun aWeakHitIsMissedInABag() {
        assertNoticed(0, "10 km/h", PhoneMotion().hit(forward, 10.0, 100).inHolder(hertz = 1.0, damping = 0.3))
    }

    // What must not count

    private fun braking() = PhoneMotion(lengthMs = 8_500).hold(backward, 1.0, 2_500).ring(forward, 0.2, 10.0, fadeMs = 2_000.0)

    private fun pothole() = PhoneMotion().push(down, 1.0, 40).push(up, 3.0, 30, atMs = 40).ring(up, 0.8, 12.0, fadeMs = 120.0, atMs = 70)

    private fun speedBump() = PhoneMotion().push(up, 1.5, 120).push(down, 0.9, 160, atMs = 120)
        .push(up, 1.5, 120, atMs = 330).push(down, 0.9, 160, atMs = 450)

    private fun speedBumpTakenFast(times: Double = 1.0) = PhoneMotion().push(up, 3.0 * times, 80)
        .push(down, 0.95 * times, 180, atMs = 80).push(up, 3.0 * times, 80, atMs = 260)

    @Test
    fun normalDrivingDoesNotCount() {
        assertNoticed(0, "braking", braking())
        assertNoticed(0, "pothole", pothole())
        assertNoticed(0, "speed bump", speedBump())
        assertNoticed(0, "speed bump taken fast", speedBumpTakenFast())
        assertNoticed(0, "door", PhoneMotion().push(left, 3.0, 12).ring(left, 1.5, 40.0, fadeMs = 40.0, atMs = 12))
        assertNoticed(0, "bad road", PhoneMotion(roughness = 0.4))
        // Long enough for more than 8 km/h, and with gravity it is nearly 3 g.
        assertNoticed(0, "dip taken fast", PhoneMotion(roughness = 0.02).push(up, 1.92, 300))
    }

    @Test
    fun normalDrivingInAFirmHolderDoesNotCount() {
        for (hertz in listOf(8.0, 12.0, 20.0)) {
            for (motion in listOf(braking(), pothole(), speedBump(), speedBumpTakenFast())) {
                assertNoticed(0, "holder $hertz Hz", motion.inHolder(hertz, damping = 0.1))
            }
        }
    }

    /** It jumps up again with [bounce] of its speed. */
    private fun dropped(fromCm: Int, stopsInMs: Int, rest: Double = 0.03, bounce: Double = 0.4): PhoneMotion {
        val seconds = sqrt(2 * fromCm / 100.0 / 9.80665)
        val fallMs = (seconds * 1_000).toInt()
        val kmh = seconds * 9.80665 * 3.6
        return PhoneMotion().fall(fallMs, rest = rest).hit(up, kmh * (1 + bounce), stopsInMs, atMs = fallMs)
    }

    @Test
    fun aFallingPhoneDoesNotCount() {
        for (cm in 5..120 step 5) {
            for (stopsInMs in listOf(8, 25, 60)) {
                assertNoticed(0, "from $cm cm, stops in $stopsInMs ms", dropped(cm, stopsInMs))
            }
        }
    }

    @Test
    fun takingThePhoneOutOfItsHolderDoesNotCount() {
        val taken = PhoneMotion().push(forward, 1.5, 150).turn(left, 120.0, 400, atMs = 50).push(up, 0.8, 200, atMs = 150)
        assertNoticed(0, "taken out", taken)
        assertNoticed(0, "turned over quickly", PhoneMotion().turn(left, 180.0, 200))
        assertNoticed(0, "speed bump soon after", speedBump().turn(left, 180.0, 300, atMs = -3_300))
    }

    // What counts by mistake

    @Test
    fun aSpeedBumpInALooseHolderCountsByMistake() {
        for (hertz in listOf(3.0, 4.0)) {
            assertNoticed(100, "holder $hertz Hz", speedBump().inHolder(hertz, damping = 0.1))
            assertNoticed(100, "fast, holder $hertz Hz", speedBumpTakenFast().inHolder(hertz, damping = 0.1))
        }
        assertNoticed(0, "holder 5 Hz", speedBump().inHolder(5.0, damping = 0.1))
        assertNoticed(100, "fast, holder 5 Hz", speedBumpTakenFast().inHolder(5.0, damping = 0.1))
    }

    @Test
    fun aSpeedBumpTakenFastCountsByMistakeWithNearlyTwiceTheForce() {
        assertNoticed(0, "1.8 times", speedBumpTakenFast(times = 1.8))
        assertEquals(100, speedBumpTakenFast(times = 2.0).noticed())
    }

    @Test
    fun aShortFallOntoASeatThatThrowsThePhoneUpCountsByMistake() {
        // Too short to be known as a fall. A higher one is, and a lower one is too weak.
        val counts = (5..30).filter { dropped(it, stopsInMs = 60, bounce = 0.6).noticed() > 0 }
        assertEquals(listOf(11, 12, 13), counts)
    }

    @Test
    fun aPhoneThatSpinsWhileItFallsOntoASeatCountsByMistake() {
        assertEquals(100, dropped(60, stopsInMs = 60, rest = 0.5).noticed())
        assertNoticed(0, "onto something hard", dropped(60, stopsInMs = 25, rest = 0.5))
    }

    @Test
    fun shakingThePhoneHardCountsByMistake() {
        assertNoticed(0, "2.5 g", PhoneMotion().ring(forward, 2.5, 4.0, fadeMs = 3_000.0))
        assertNoticed(100, "4 g", PhoneMotion().ring(forward, 4.0, 4.0, fadeMs = 3_000.0))
    }

    // The values as they come

    private val crash = PhoneMotion().hit(forward, 43.0, 118)
    private val asHeld = Turn(Vector.Left, 70.0)
    private val crashValues = crash.measured(asHeld, range = 8.0)

    @Test
    fun oneImpactIsToldOnceAndTheNextAgain() {
        val at = detect(crashValues).single()
        assertTrue(at in 5_040..5_120, "at $at ms")

        val twice = PhoneMotion(lengthMs = 9_000).hit(forward, 30.0, 100).hit(left, 30.0, 100, atMs = 1_500)
        assertEquals(2, detect(twice.measured(asHeld, range = 8.0)).size)
    }

    @Test
    fun theRateOfTheSensorDoesNotMatter() {
        for (stepMs in listOf(2, 5, 10, 20)) {
            assertEquals(1, detect(crash.measured(asHeld, 8.0, stepMs)).size, "crash, every $stepMs ms")
            assertEquals(0, detect(speedBumpTakenFast().measured(asHeld, 8.0, stepMs)).size, "bump, every $stepMs ms")
        }
    }

    @Test
    fun missingAndUnevenValuesDoNotMatter() {
        repeat(50) { seed ->
            val random = Random(seed)
            assertEquals(1, detect(crashValues.filter { random.nextInt(4) > 0 }).size, "crash, seed $seed")
            val bump = speedBumpTakenFast().measured(asHeld, 8.0).filter { random.nextInt(4) > 0 }
            assertEquals(0, detect(bump).size, "bump, seed $seed")
        }
    }

    @Test
    fun aGapIsNotFilledWithTheForceBesideIt() {
        // Two strong values, 100 ms apart. If the force had lasted all that time it would be 29 km/h.
        val quiet = PhoneMotion().measured(asHeld, 16.0)
        val strong = Measured(quiet.last().timeNs + 10_000_000, 8f, 0f, 1f)
        val later = Measured(strong.timeNs + 100_000_000, 8f, 0f, 1f)
        assertEquals(0, detect(quiet + strong + later).size)
    }

    @Test
    fun valuesThatSayNothingAreLeftOut() {
        val broken = crashValues.flatMap {
            listOf(it, it, Measured(it.timeNs - 50_000_000, 9f, 9f, 9f), Measured(it.timeNs + 1, Float.NaN, 0f, 0f))
        }
        assertEquals(detect(crashValues), detect(broken))
    }

    @Test
    fun withoutTwoSecondsOfValuesNothingIsDecided() {
        fun from(ms: Long) = crashValues.filter { it.timeNs >= ms * 1_000_000 }
        assertEquals(0, detect(from(3_100)).size)
        assertEquals(1, detect(from(2_900)).size)

        val beforeAGap = crashValues.filter { it.timeNs / 1_000_000 !in 1_000L..4_900L }
        assertEquals(0, detect(beforeAGap).size)
    }

    @Test
    fun aNewPositionOfThePhoneIsLearned() {
        // With the gravity of the old position this hit would be cancelled out.
        val motion = PhoneMotion(lengthMs = 28_000).turn(left, 180.0, 400, atMs = 11_000).hit(down, 12.0, 150, atMs = 20_000)
        assertEquals(1, detect(motion.measured(asHeld, 8.0)).size)
    }

    // The position

    private fun afterPositions(vararg seconds: Pair<IntRange, Boolean>, everySeconds: Int = 1): Int {
        val detector = ImpactDetector()
        val crashSecond = 400
        for ((range, isStanding) in seconds) {
            for (second in range step everySeconds) detector.addPosition(second * 1_000_000_000L, isStanding)
        }
        val shiftNs = (crashSecond - 5) * 1_000_000_000L
        return detect(crashValues.map { Measured(it.timeNs + shiftNs, it.x, it.y, it.z) }, detector).size
    }

    @Test
    fun nothingCountsIfTheCarIsKnownToHaveStoodForFiveMinutes() {
        assertEquals(0, afterPositions(95..400 to true))
        assertEquals(0, afterPositions(95..399 to true, everySeconds = 8))
    }

    @Test
    fun itCountsIfTheCarHasNotStoodThatLongOrThatIsNotKnown() {
        assertEquals(1, afterPositions())
        assertEquals(1, afterPositions(110..400 to true), "not long enough")
        assertEquals(1, afterPositions(50..300 to true, 301..302 to false, 303..400 to true), "has moved")
        assertEquals(1, afterPositions(50..200 to true, 215..400 to true), "not known in between")
        assertEquals(1, afterPositions(50..380 to true), "not known any more")
        assertEquals(1, afterPositions(50..399 to true, 400..400 to false), "moves again")
    }

    private companion object {
        val RANGES = listOf(4.0, 8.0, 16.0)
    }

    // The figures

    @Test
    fun itTellsHowStrongAnImpactWas() {
        val detector = ImpactDetector()
        val values = PhoneMotion(roughness = 0.0).hit(forward, 20.0, 100).measured(Turn(Vector.Up, 30.0), 16.0)
        val figures = values.mapNotNull {
            detector.addAcceleration(it.timeNs, it.x, it.y, it.z)
            detector.figures
        }.reduce(ImpactFigures::orHigher)
        assertEquals(20.0, figures.changeOfSpeed.toDouble(), 0.2)
        // 11.3 g ahead and gravity across it, a little less by the mean of ten milliseconds.
        assertEquals(11.3, figures.highest.toDouble(), 0.3)
        assertTrue(figures.strongMs in 60..80, "${figures.strongMs} ms")
        assertNull(detector.figures, "More than a second later")
    }

    @Test
    fun aHitThatIsTooWeakHasFiguresToo() {
        val detector = ImpactDetector()
        val values = PhoneMotion().hit(forward, 6.0, 100).measured(Turn(Vector.Up, 0.0), 16.0)
        val figures = values.mapNotNull {
            assertFalse(detector.addAcceleration(it.timeNs, it.x, it.y, it.z))
            detector.figures
        }.reduce(ImpactFigures::orHigher)
        assertEquals(6.0, figures.changeOfSpeed.toDouble(), 0.6)
    }

    @Test
    fun withoutAJoltThereAreNoFigures() {
        val detector = ImpactDetector()
        for (it in PhoneMotion().measured(Turn(Vector.Up, 0.0), 16.0)) {
            detector.addAcceleration(it.timeNs, it.x, it.y, it.z)
            assertNull(detector.figures)
        }
    }
}
