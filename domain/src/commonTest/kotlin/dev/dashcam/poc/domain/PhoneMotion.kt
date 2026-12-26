package dev.dashcam.poc.domain

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** A direction, or an acceleration in g. In the car, x points forward, y to the left and z up. */
data class Vector(val x: Double, val y: Double, val z: Double) {
    operator fun plus(other: Vector) = Vector(x + other.x, y + other.y, z + other.z)
    operator fun times(factor: Double) = Vector(x * factor, y * factor, z * factor)

    companion object {
        val Forward = Vector(1.0, 0.0, 0.0)
        val Left = Vector(0.0, 1.0, 0.0)
        val Up = Vector(0.0, 0.0, 1.0)
    }
}

/** How the phone is turned: by [degrees] around [axis], which has the length 1. */
class Turn(private val axis: Vector, private val degrees: Double) {
    operator fun invoke(v: Vector): Vector {
        val sin = sin(degrees * PI / 180)
        val cos = cos(degrees * PI / 180)
        val along = (axis.x * v.x + axis.y * v.y + axis.z * v.z) * (1 - cos)
        val cross = Vector(axis.y * v.z - axis.z * v.y, axis.z * v.x - axis.x * v.z, axis.x * v.y - axis.y * v.x)
        return v * cos + cross * sin + axis * along
    }

    companion object {
        fun any(random: Random): Turn {
            var v: Vector
            var length: Double
            do {
                v = Vector(random.nextDouble(-1.0, 1.0), random.nextDouble(-1.0, 1.0), random.nextDouble(-1.0, 1.0))
                length = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
            } while (length > 1 || length < 0.1)
            return Turn(v * (1 / length), random.nextDouble(0.0, 360.0))
        }
    }
}

/**
 * What a phone feels in a car, made up, with a value for every millisecond: gravity, some unrest of the road, and what
 * is added. **Not measured:** it shows what the rule does with such a signal, not how cars and phones really behave.
 */
class PhoneMotion(private val lengthMs: Int = EVENT_MS + 1_500, roughness: Double = 0.1) {
    private val gravity = DoubleArray(lengthMs) { 1.0 }
    private val turns = arrayOfNulls<Turn>(lengthMs)
    private val forces = Random(7).let { random ->
        // So that the mean of ten values is about as large as the roughness.
        val largest = sqrt(3.0) * roughness * sqrt(10.0)
        Array(lengthMs) { Vector(random.upTo(largest), random.upTo(largest), random.upTo(largest)) }
    }

    private fun Random.upTo(largest: Double) = if (largest == 0.0) 0.0 else nextDouble(-largest, largest)

    /** A push that swells and fades. In g. */
    fun push(direction: Vector, peak: Double, lengthMs: Int, atMs: Int = 0) = apply {
        for (ms in 0 until lengthMs) add(atMs + ms, direction * (peak * (1 - cos(2 * PI * ms / lengthMs)) / 2))
    }

    /** A push of the same shape, given by the change of speed that it causes. */
    fun hit(direction: Vector, kmh: Double, lengthMs: Int, atMs: Int = 0) =
        push(direction, peakOf(kmh, lengthMs), lengthMs, atMs)

    fun hold(direction: Vector, force: Double, lengthMs: Int, atMs: Int = 0) = apply {
        for (ms in 0 until lengthMs) add(atMs + ms, direction * (force * minOf(1.0, ms / 200.0, (lengthMs - ms) / 200.0)))
    }

    /** Swings and dies away, to a third within [fadeMs]. */
    fun ring(direction: Vector, peak: Double, hertz: Double, fadeMs: Double, atMs: Int = 0) = apply {
        for (ms in 0 until lengthMs - EVENT_MS - atMs) {
            add(atMs + ms, direction * (peak * exp(-ms / fadeMs) * sin(2 * PI * hertz * ms / 1_000)))
        }
    }

    /** Falls freely, without the unrest of the road. A phone that turns while it falls still feels a [rest]. */
    fun fall(lengthMs: Int, atMs: Int = 0, rest: Double = 0.03) = apply {
        for (ms in EVENT_MS + atMs until EVENT_MS + atMs + lengthMs) {
            gravity[ms] = rest
            forces[ms] = Vector(0.0, 0.0, 0.0)
        }
    }

    /** Is turned by [degrees] and stays like that. */
    fun turn(axis: Vector, degrees: Double, lengthMs: Int, atMs: Int = 0) = apply {
        for (ms in EVENT_MS + atMs until this.lengthMs) {
            val done = minOf(1.0, (ms - EVENT_MS - atMs) / lengthMs.toDouble())
            turns[ms] = Turn(axis, degrees * done)
        }
    }

    private fun add(ms: Int, force: Vector) {
        forces[EVENT_MS + ms] += force
    }

    /** Puts the phone into a holder that gives: it swings with [hertz], and [damping] says how fast that ends. */
    fun inHolder(hertz: Double, damping: Double) = apply {
        val w = 2 * PI * hertz
        var way = Vector(0.0, 0.0, 0.0)
        var speed = Vector(0.0, 0.0, 0.0)
        for (ms in 0 until lengthMs) {
            val felt = way * (-w * w) + speed * (-2 * damping * w)
            speed += (felt + forces[ms] * -1.0) * 0.001
            way += speed * 0.001
            forces[ms] = felt
        }
    }

    /** What the sensor of a phone in the position [turn] tells: the mean over every [stepMs], and at most [range] g on an axis. */
    fun measured(turn: Turn, range: Double, stepMs: Int = 10, offsetMs: Int = 0): List<Measured> =
        (offsetMs + stepMs..lengthMs step stepMs).map { end ->
            var sum = Vector(0.0, 0.0, 0.0)
            for (ms in end - stepMs until end) {
                val inCar = forces[ms] + Vector.Up * gravity[ms]
                sum += turns[ms]?.invoke(inCar) ?: inCar
            }
            val v = turn(sum * (1.0 / stepMs))
            Measured(end * 1_000_000L, v.x.cut(range), v.y.cut(range), v.z.cut(range))
        }

    private fun Double.cut(range: Double) = coerceIn(-range, range).toFloat()

    companion object {
        /** What is added begins here, after some seconds of quiet driving. */
        const val EVENT_MS = 5_000

        fun peakOf(kmh: Double, lengthMs: Int) = 2 * kmh / 3.6 / 9.80665 / (lengthMs / 1_000.0)
    }
}

class Measured(val timeNs: Long, val x: Float, val y: Float, val z: Float)
