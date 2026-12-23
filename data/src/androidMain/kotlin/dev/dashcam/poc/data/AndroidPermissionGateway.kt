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

    /** Call from onCreate; Android requires registration before the activity starts. */
    fun attach(activity: ComponentActivity) {
        this.activity = activity
        launcher = activity.registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { results ->
            requestedBefore += results.keys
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
        notifications = AppPermission.Notifications.androidName?.let(::status) ?: PermissionStatus.Granted,
    )

    override suspend fun request(permissions: Set<AppPermission>): PermissionState {
        val names = permissions.mapNotNull { it.androidName }
        val launcher = launcher ?: return current()
        if (names.isEmpty()) return current()
        val request = pendingRequest ?: CompletableDeferred<Unit>().also {
            pendingRequest = it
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

    /** Null if this Android version needs no permission for it. */
    private val AppPermission.androidName: String?
        get() = when (this) {
            AppPermission.Camera -> Manifest.permission.CAMERA
            AppPermission.Microphone -> Manifest.permission.RECORD_AUDIO
            AppPermission.Notifications ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.POST_NOTIFICATIONS
                } else {
                    null
                }
        }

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
