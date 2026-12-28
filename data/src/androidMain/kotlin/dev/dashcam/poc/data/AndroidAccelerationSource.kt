package dev.dashcam.poc.data

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.dashcam.poc.domain.ACCELERATIONS_PER_SECOND
import dev.dashcam.poc.domain.Acceleration
import dev.dashcam.poc.domain.AccelerationSensor
import dev.dashcam.poc.domain.AccelerationSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlin.math.abs

/** Up to 200 values a second need no permission. Behind another app, a running service with a notification is needed. */
class AndroidAccelerationSource(context: Context, private val clock: TripClock) : AccelerationSource {
    private val manager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val accelerometer: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    override val sensor: AccelerationSensor? =
        accelerometer?.let { AccelerationSensor("${it.vendor} ${it.name}", it.maximumRange / SensorManager.STANDARD_GRAVITY) }

    override fun values(): Flow<Acceleration> = callbackFlow {
        // Neither the one that draws the page nor any that writes the video.
        val thread = HandlerThread("acceleration").apply { start() }
        val listener = object : SensorEventListener {
            private var correctionNs: Long? = null

            override fun onSensorChanged(event: SensorEvent) {
                val correctionNs = correctionNs
                    ?: clockCorrection(event.timestamp, SystemClock.elapsedRealtimeNanos()).also { correctionNs = it }
                val (x, y, z) = event.values
                trySend(
                    Acceleration(
                        event.timestamp + correctionNs,
                        x / SensorManager.STANDARD_GRAVITY,
                        y / SensorManager.STANDARD_GRAVITY,
                        z / SensorManager.STANDARD_GRAVITY,
                    ),
                )
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        try {
            val hasBegun = manager?.registerListener(listener, accelerometer, INTERVAL_US, PACKET_US, Handler(thread.looper))
            check(hasBegun == true) { "The sensor cannot be used" }
            awaitClose()
        } finally {
            manager?.unregisterListener(listener)
            thread.quitSafely()
        }
    }.buffer(Channel.UNLIMITED)

    override fun timeMs(tripId: Long, timeNs: Long): Long {
        val sinceStartOfPhoneMs = timeNs / 1_000_000
        return clock.startOfPhoneMs(tripId)?.plus(sinceStartOfPhoneMs)
            ?: (clock.now() - SystemClock.elapsedRealtime() + sinceStartOfPhoneMs)
    }

    private companion object {
        const val INTERVAL_US = 1_000_000 / ACCELERATIONS_PER_SECOND

        /** So the sensor can collect while the processor rests. Longer would lose more at the end of a recording. */
        const val PACKET_US = 500_000
    }
}

/**
 * Some phones count from another moment than Android asks for. What makes the first value one of now, if it is further
 * away than a packet can be late.
 */
internal fun clockCorrection(firstNs: Long, nowNs: Long): Long =
    if (abs(nowNs - firstNs) > 10_000_000_000) nowNs - firstNs else 0
