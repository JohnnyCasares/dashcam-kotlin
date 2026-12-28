package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.Flow

/** In g, on the three axes of the phone, with gravity. [timeNs] is by the clock of the sensor, when it was measured. */
class Acceleration(val timeNs: Long, val x: Float, val y: Float, val z: Float)

/** [range] is how much it can measure on each axis, in g. */
data class AccelerationSensor(val name: String, val range: Float)

interface AccelerationSource {
    /** Null if the phone has none. */
    val sensor: AccelerationSensor?

    /**
     * About [ACCELERATIONS_PER_SECOND], in packets, for as long as this is collected. None is lost if the collector is
     * slow. Fails if the sensor cannot be used.
     */
    fun values(): Flow<Acceleration>

    /** What time [timeNs] was, in the time of this trip. */
    fun timeMs(tripId: Long, timeNs: Long): Long
}

const val ACCELERATIONS_PER_SECOND = 100
