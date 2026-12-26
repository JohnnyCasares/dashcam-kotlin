package dev.dashcam.poc.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build

internal enum class LowRateResult(val key: String) { Pictures("pictures"), NoPictures("no_pictures") }

/**
 * What came of recording with fewer pictures, for each camera or pair. It costs a whole recording to find that out, so
 * it is remembered, but only as long as [version] stays the same: an update can change it.
 */
class LowRateResults(private val preferences: SharedPreferences, private val version: String) {

    internal operator fun get(cameraIds: List<String>): LowRateResult? {
        val stored = preferences.getString(key(cameraIds), null)
        return LowRateResult.entries.find { valueOf(it) == stored }
    }

    internal operator fun set(cameraIds: List<String>, result: LowRateResult?) {
        if (get(cameraIds) != result) preferences.edit().putString(key(cameraIds), result?.let(::valueOf)).apply()
    }

    private fun key(cameraIds: List<String>) = "low_rate:${cameraIds.joinToString("+")}"

    private fun valueOf(result: LowRateResult) = "${result.key} $version"
}

/** Changes with every update of the app and of Android. */
fun installedVersion(context: Context): String =
    "${context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode} ${Build.FINGERPRINT}"
