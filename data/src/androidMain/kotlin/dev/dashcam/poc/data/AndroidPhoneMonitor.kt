package dev.dashcam.poc.data

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import dev.dashcam.poc.domain.HeatStatus
import dev.dashcam.poc.domain.PhoneDescription
import dev.dashcam.poc.domain.PhoneFigures
import dev.dashcam.poc.domain.PhoneLogEvent
import dev.dashcam.poc.domain.PhoneMonitor
import dev.dashcam.poc.domain.PowerSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

/** Asks Android only when [read] is called. None of this needs a permission. */
class AndroidPhoneMonitor(
    private val context: Context,
    private val clock: TripClock,
    private val freeStorageBytes: suspend () -> Long,
) : PhoneMonitor {
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val activities = context.getSystemService(ActivityManager::class.java)

    override val description: PhoneDescription
        get() = PhoneDescription(
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            system = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
        )

    override fun timeMs(tripId: Long): Long =
        clock.startOfPhoneMs(tripId)?.plus(SystemClock.elapsedRealtime()) ?: clock.now()

    override suspend fun read(): PhoneFigures {
        val freeStorage = orNull { freeStorageBytes() }
        return withContext(Dispatchers.IO) {
            // Android keeps the last one, so nothing has to listen for changes.
            val state = orNull { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
            PhoneFigures(
                batteryPercent = state?.batteryPercent(),
                chargeMicroampereHours = batteryProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
                currentMicroamperes = batteryProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
                power = state?.value(BatteryManager.EXTRA_PLUGGED)?.let(::powerSourceFor),
                isCharging = state?.value(BatteryManager.EXTRA_STATUS)?.let {
                    it == BatteryManager.BATTERY_STATUS_CHARGING || it == BatteryManager.BATTERY_STATUS_FULL
                },
                temperature = state?.value(BatteryManager.EXTRA_TEMPERATURE)?.div(10f),
                heat = orNull { heatStatus() },
                headroom = orNull { headroom() },
                appProcessorMs = Process.getElapsedCpuTime(),
                freeStorageBytes = freeStorage,
                freeMemoryBytes = orNull { ActivityManager.MemoryInfo().also(activities::getMemoryInfo).availMem },
                isScreenOn = orNull { power.isInteractive },
                brightness = systemSetting(Settings.System.SCREEN_BRIGHTNESS),
                isBrightnessAutomatic = systemSetting(Settings.System.SCREEN_BRIGHTNESS_MODE)
                    ?.let { it == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC },
            )
        }
    }

    override fun events(): Flow<PhoneLogEvent> = flowOfSources(::listenToSystem, ::listenToHeat)

    private fun listenToSystem(send: (PhoneLogEvent) -> Unit): () -> Unit {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                EVENTS[intent.action]?.let(send)
            }
        }
        context.registerReceiver(receiver, IntentFilter().apply { EVENTS.keys.forEach(::addAction) })
        return { context.unregisterReceiver(receiver) }
    }

    private fun listenToHeat(send: (PhoneLogEvent) -> Unit): () -> Unit {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return {}
        // Android also reports the status at once, which is no change.
        var last = power.currentThermalStatus
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            if (status != last) send(PhoneLogEvent.Heat)
            last = status
        }
        power.addThermalStatusListener(context.mainExecutor, listener)
        return { power.removeThermalStatusListener(listener) }
    }

    private fun batteryProperty(id: Int): Int? = orNull { battery.getIntProperty(id) }?.takeIf { it != Int.MIN_VALUE }

    private fun systemSetting(name: String): Int? = orNull { Settings.System.getInt(context.contentResolver, name) }

    private fun Intent.batteryPercent(): Int? {
        val level = value(BatteryManager.EXTRA_LEVEL) ?: return null
        val scale = value(BatteryManager.EXTRA_SCALE)?.takeIf { it > 0 } ?: return null
        return level * 100 / scale
    }

    private fun Intent.value(name: String): Int? = if (hasExtra(name)) getIntExtra(name, 0) else null

    private fun heatStatus(): HeatStatus? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) null else heatStatusFor(power.currentThermalStatus)

    private fun headroom(): Float? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        null
    } else {
        power.getThermalHeadroom(0).takeIf { it.isFinite() }
    }

    private companion object {
        /** Only what Android itself can send, so the receiver needs no flag that says who else may. */
        val EVENTS = mapOf(
            Intent.ACTION_SCREEN_ON to PhoneLogEvent.ScreenOn,
            Intent.ACTION_SCREEN_OFF to PhoneLogEvent.ScreenOff,
            Intent.ACTION_POWER_CONNECTED to PhoneLogEvent.ChargerOn,
            Intent.ACTION_POWER_DISCONNECTED to PhoneLogEvent.ChargerOff,
        )
    }
}

/** A phone that fails here simply does not tell. */
private inline fun <T> orNull(ask: () -> T): T? = try {
    ask()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/**
 * Each source gets what to call with its events, and returns what ends it. If one fails, at the start or at the end,
 * the others still begin and end.
 */
internal fun <T> flowOfSources(vararg sources: (send: (T) -> Unit) -> () -> Unit): Flow<T> = callbackFlow {
    val ends = sources.mapNotNull { source -> orNull { source { trySend(it) } } }
    awaitClose { ends.forEach { end -> orNull(end) } }
}

internal fun powerSourceFor(plugged: Int): PowerSource = when (plugged) {
    0 -> PowerSource.Battery
    BatteryManager.BATTERY_PLUGGED_AC -> PowerSource.Mains
    BatteryManager.BATTERY_PLUGGED_USB -> PowerSource.Usb
    BatteryManager.BATTERY_PLUGGED_WIRELESS -> PowerSource.Wireless
    else -> PowerSource.Other
}

/** Android numbers them in this order. */
internal fun heatStatusFor(thermalStatus: Int): HeatStatus? = HeatStatus.entries.getOrNull(thermalStatus)
