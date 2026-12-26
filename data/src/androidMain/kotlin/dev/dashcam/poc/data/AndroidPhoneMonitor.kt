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
import dev.dashcam.poc.domain.HeatReading
import dev.dashcam.poc.domain.HeatStatus
import dev.dashcam.poc.domain.Measurement
import dev.dashcam.poc.domain.PhoneDescription
import dev.dashcam.poc.domain.PhoneFigures
import dev.dashcam.poc.domain.PhoneLogEvent
import dev.dashcam.poc.domain.PhoneMonitor
import dev.dashcam.poc.domain.PowerSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Asks Android only when [read] is called. None of this needs a permission. Android's heat service can hang, and with it
 * whoever asks, so it has a thread of its own that nobody waits for.
 */
class AndroidPhoneMonitor(
    private val context: Context,
    private val clock: TripClock,
    private val freeStorageBytes: suspend () -> Long,
) : PhoneMonitor {
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val activities = context.getSystemService(ActivityManager::class.java)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val heatThread = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val heatService = PatientCaller(heatThread)

    /** Android gives no number to an app that asks too often. */
    private val headroom = SparseReading(HEAT_INTERVAL_MS, SystemClock::elapsedRealtime) { orNull(::askForHeadroom) }
    private val batteryTemperature = SparseReading(HEAT_INTERVAL_MS, SystemClock::elapsedRealtime) {
        batteryState()?.value(BatteryManager.EXTRA_TEMPERATURE)?.let(::batteryTemperatureFor)
    }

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
            val state = batteryState()
            val heat = askForHeat()
            val temperature = batteryTemperature.read()
            PhoneFigures(
                batteryPercent = state?.batteryPercent(),
                chargeMicroampereHours = batteryProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
                currentMicroamperes = batteryProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
                power = state?.value(BatteryManager.EXTRA_PLUGGED)?.let(::powerSourceFor),
                isCharging = state?.value(BatteryManager.EXTRA_STATUS)?.let {
                    it == BatteryManager.BATTERY_STATUS_CHARGING || it == BatteryManager.BATTERY_STATUS_FULL
                },
                temperature = temperature?.value,
                heat = heat?.status,
                headroom = heat?.headroom?.value,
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

    override suspend fun readHeat(): HeatReading? {
        val heat = askForHeat() ?: return null
        return HeatReading(
            atMs = SystemClock.elapsedRealtime(),
            status = heat.status,
            headroom = heat.headroom,
            battery = withContext(Dispatchers.IO) { batteryTemperature.read() },
        )
    }

    private class Heat(val status: HeatStatus?, val headroom: Measurement?)

    /** Null if the heat service hangs. */
    private suspend fun askForHeat(): Heat? =
        heatService.ask { Heat(status = orNull { heatStatus() }, headroom = headroom.read()) }

    override suspend fun headroomLimits(): Map<HeatStatus, Float> =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            emptyMap()
        } else {
            heatService.ask { headroomLimitsFor(orNull { power.thermalHeadroomThresholds }.orEmpty()) }.orEmpty()
        }

    override fun events(): Flow<PhoneLogEvent> =
        merge(flowOfSources(background, ::listenToSystem), flowOfSources(heatThread, ::listenToHeat))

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

    /** Android keeps the last one, so nothing has to listen for changes. */
    private fun batteryState(): Intent? =
        orNull { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }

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

    private fun askForHeadroom(): Float? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        null
    } else {
        power.getThermalHeadroom(0).takeIf { it.isFinite() }
    }

    private companion object {
        const val HEAT_INTERVAL_MS = 10_000L

        /** Only what Android itself can send, so the receiver needs no flag that says who else may. */
        val EVENTS = mapOf(
            Intent.ACTION_SCREEN_ON to PhoneLogEvent.ScreenOn,
            Intent.ACTION_SCREEN_OFF to PhoneLogEvent.ScreenOff,
            Intent.ACTION_POWER_CONNECTED to PhoneLogEvent.ChargerOn,
            Intent.ACTION_POWER_DISCONNECTED to PhoneLogEvent.ChargerOff,
        )
    }
}

/** A phone that fails here simply does not tell. On an unusual one even a method can be missing, which is an Error. */
private inline fun <T> orNull(ask: () -> T): T? = try {
    ask()
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    null
}

/** Asks at most once in [intervalMs] and repeats the last answer in between, also if that was none. */
internal class SparseReading(
    private val intervalMs: Long,
    private val nowMs: () -> Long,
    private val ask: () -> Float?,
) {
    private var askedMs: Long? = null
    private var answer: Float? = null

    /** The same time tells that it is the same answer. */
    @Synchronized
    fun read(): Measurement? {
        val now = nowMs()
        val asked = askedMs?.takeIf { now - it < intervalMs } ?: now.also {
            askedMs = it
            answer = ask()
        }
        return answer?.let { Measurement(it, asked) }
    }
}

/** In degrees Celsius. Null outside 0 to 70, where a reading is more likely an error than a temperature. */
internal fun batteryTemperatureFor(tenths: Int): Float? = (tenths / 10f).takeIf { it in 0f..70f }

/**
 * Each source gets what to call with its events, and returns what ends it. If one fails, at the start or at the end,
 * the others still begin and end. They do so in [background] and not in the flow itself, whose end would otherwise wait
 * for a source that hangs. One that has begun is always ended, even if it only gets there after the flow is over.
 */
internal fun <T> flowOfSources(
    background: CoroutineScope,
    vararg sources: (send: (T) -> Unit) -> () -> Unit,
): Flow<T> = callbackFlow {
    val ends = sources.map { source -> background.async { orNull { source { trySend(it) } } } }
    awaitClose {
        for (end in ends) background.launch { end.await()?.let { orNull(it) } }
    }
}

internal fun powerSourceFor(plugged: Int): PowerSource = when (plugged) {
    0 -> PowerSource.Battery
    BatteryManager.BATTERY_PLUGGED_AC -> PowerSource.Mains
    BatteryManager.BATTERY_PLUGGED_USB -> PowerSource.Usb
    BatteryManager.BATTERY_PLUGGED_WIRELESS -> PowerSource.Wireless
    else -> PowerSource.Other
}

/** What makes no sense as a limit is left out. */
internal fun headroomLimitsFor(thresholds: Map<Int, Float>): Map<HeatStatus, Float> =
    thresholds.entries.mapNotNull { (status, limit) ->
        heatStatusFor(status)?.takeIf { limit.isFinite() && limit > 0 }?.let { it to limit }
    }.toMap()

/** Android numbers them in this order. */
internal fun heatStatusFor(thermalStatus: Int): HeatStatus? = HeatStatus.entries.getOrNull(thermalStatus)
