package dev.dashcam.poc.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build

/**
 * The cameras that delivered nothing when asked for fewer pictures. It costs a whole recording to find that out, so it
 * is remembered, but only as long as [version] stays the same: an update can have repaired it.
 */
class LowRateFailures(private val preferences: SharedPreferences, private val version: String) {

    operator fun contains(cameraIds: List<String>): Boolean = preferences.getString(key(cameraIds), null) == version

    fun add(cameraIds: List<String>) = store(cameraIds, version)

    fun remove(cameraIds: List<String>) = store(cameraIds, null)

    private fun store(cameraIds: List<String>, value: String?) =
        preferences.edit().putString(key(cameraIds), value).apply()

    private fun key(cameraIds: List<String>) = "no_pictures_at_low_rate:${cameraIds.joinToString("+")}"
}

/** Changes with every update of the app and of Android. */
fun installedVersion(context: Context): String =
    "${context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode} ${Build.FINGERPRINT}"
