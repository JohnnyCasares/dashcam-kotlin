package dev.dashcam.poc.data

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.dashcam.poc.domain.LocationSource
import dev.dashcam.poc.domain.LocationUpdate
import dev.dashcam.poc.domain.TrackPoint
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/** Android's own service, so that this works on phones without Google's. */
class AndroidLocationSource(context: Context, private val clock: TripClock) : LocationSource {
    private val manager = context.getSystemService(LocationManager::class.java)

    override var intervalMs: Long? = null
        private set

    override fun isTurnedOn(): Boolean = manager.isLocationEnabled

    /** Without the permission Android throws, which ends the flow. */
    @SuppressLint("MissingPermission")
    override fun updates(
        tripId: Long,
        isPrecise: Boolean,
        intervalMs: StateFlow<Long>,
    ): Flow<LocationUpdate> = callbackFlow {
        val provider = if (isPrecise) LocationManager.GPS_PROVIDER else approximateProvider()
        val startOfPhoneMs = clock.startOfPhoneMs(tripId)
        if (startOfPhoneMs == null || provider == null || provider !in manager.allProviders) {
            trySend(LocationUpdate.Unavailable)
            close()
            return@callbackFlow
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(location.toUpdate(startOfPhoneMs))
            }

            override fun onProviderEnabled(provider: String) {
                trySend(LocationUpdate.Switched(isOn = true))
            }

            override fun onProviderDisabled(provider: String) {
                trySend(LocationUpdate.Switched(isOn = false))
            }

            @Deprecated("Android 9 still calls it")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        trySend(LocationUpdate.Switched(manager.isProviderEnabled(provider)))
        fun request(intervalMs: Long) {
            manager.requestLocationUpdates(provider, intervalMs, 0f, listener, Looper.getMainLooper())
            this@AndroidLocationSource.intervalMs = intervalMs
        }
        request(intervalMs.value)
        launch {
            intervalMs.collect { wanted ->
                if (wanted == this@AndroidLocationSource.intervalMs) return@collect
                try {
                    // The same listener, so this takes the place of the request before.
                    request(wanted)
                } catch (e: RuntimeException) {
                    // That one goes on then.
                    Log.w(TAG, "Cannot change how often the position is asked for: ${e::class.simpleName}")
                }
            }
        }
        awaitClose {
            this@AndroidLocationSource.intervalMs = null
            manager.removeUpdates(listener)
        }
    }

    /** Before Android 12, GPS is only for apps that may know the precise position. */
    private fun approximateProvider(): String? = when {
        LocationManager.NETWORK_PROVIDER in manager.allProviders -> LocationManager.NETWORK_PROVIDER
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> LocationManager.FUSED_PROVIDER
        else -> null
    }

    private fun Location.toUpdate(startOfPhoneMs: Long): LocationUpdate {
        val sinceStartMs = elapsedRealtimeNanos / 1_000_000
        return LocationUpdate.Position(
            TrackPoint(
                timeMs = startOfPhoneMs + sinceStartMs,
                latitude = latitude,
                longitude = longitude,
                speed = if (hasSpeed()) speed else null,
                accuracy = if (hasAccuracy()) accuracy else null,
                // Other providers put the phone's own clock there.
                satelliteTimeMs = time.takeIf { provider == LocationManager.GPS_PROVIDER && it >= EARLIEST_TIME_MS },
            ),
            age = (SystemClock.elapsedRealtime() - sinceStartMs).milliseconds,
        )
    }

    private companion object {
        const val TAG = "DashCamLocation"

        /** 1 January 2026. Old receivers can be off by 1,024 weeks, because satellites count only so far. */
        const val EARLIEST_TIME_MS = 1_767_225_600_000L
    }
}
