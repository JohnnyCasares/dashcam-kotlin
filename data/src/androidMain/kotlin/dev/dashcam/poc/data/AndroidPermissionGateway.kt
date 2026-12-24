package dev.dashcam.poc.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import kotlinx.coroutines.CompletableDeferred

class AndroidPermissionGateway(private val context: Context) : PermissionGateway {
    private var activity: ComponentActivity? = null
    private var launcher: ActivityResultLauncher<Array<String>>? = null
    private var pendingRequest: CompletableDeferred<Unit>? = null
    private val requestedBefore = mutableSetOf<String>()
    private var wasLocationAllowed = false

    /** Call from onCreate; Android requires registration before the activity starts. */
    fun attach(activity: ComponentActivity) {
        this.activity = activity
        launcher = activity.registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { results ->
            // Whoever chooses the approximate location in the first dialog was not asked about the precise one yet.
            val isFirstChoice = !wasLocationAllowed && isLocationAllowed()
            requestedBefore += if (isFirstChoice) results.keys - Manifest.permission.ACCESS_FINE_LOCATION else results.keys
            completeRequest()
        }
    }

    /** Does nothing if a newer activity has attached itself meanwhile. */
    fun detach(activity: ComponentActivity) {
        if (this.activity !== activity) return
        this.activity = null
        launcher = null
        completeRequest()
    }

    override fun current() = PermissionState(
        camera = status(Manifest.permission.CAMERA),
        microphone = status(Manifest.permission.RECORD_AUDIO),
        notifications = AppPermission.Notifications.androidNames.firstOrNull()?.let(::status) ?: PermissionStatus.Granted,
        location = status(Manifest.permission.ACCESS_COARSE_LOCATION),
        preciseLocation = status(Manifest.permission.ACCESS_FINE_LOCATION),
    )

    override suspend fun request(permissions: Set<AppPermission>): PermissionState {
        val names = permissions.flatMap { it.androidNames }
        val launcher = launcher ?: return current()
        if (names.isEmpty()) return current()
        val request = pendingRequest ?: CompletableDeferred<Unit>().also {
            pendingRequest = it
            wasLocationAllowed = isLocationAllowed()
            launcher.launch(names.toTypedArray())
        }
        request.await()
        return current()
    }

    override fun openAppSettings() {
        activity?.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ),
        )
    }

    /** Empty if this Android version needs no permission for it. */
    private val AppPermission.androidNames: List<String>
        get() = when (this) {
            AppPermission.Camera -> listOf(Manifest.permission.CAMERA)
            AppPermission.Microphone -> listOf(Manifest.permission.RECORD_AUDIO)
            AppPermission.Notifications ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    listOf(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    emptyList()
                }
            // Android asks for the precise one only together with the other, and the user picks one.
            AppPermission.Location ->
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }

    private fun isLocationAllowed() = status(Manifest.permission.ACCESS_COARSE_LOCATION) == PermissionStatus.Granted

    private fun completeRequest() {
        pendingRequest?.complete(Unit)
        pendingRequest = null
    }

    private fun status(permission: String): PermissionStatus = when {
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ->
            PermissionStatus.Granted
        // Android gives the same answer before the first request, hence the check.
        permission in requestedBefore && activity?.shouldShowRequestPermissionRationale(permission) == false ->
            PermissionStatus.PermanentlyDenied
        else -> PermissionStatus.Denied
    }
}
