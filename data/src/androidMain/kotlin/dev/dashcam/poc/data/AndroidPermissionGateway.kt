package dev.dashcam.poc.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import kotlinx.coroutines.CompletableDeferred

class AndroidPermissionGateway(private val context: Context) : PermissionGateway {
    private var activity: ComponentActivity? = null
    private var launcher: ActivityResultLauncher<Array<String>>? = null
    private var pendingRequest: CompletableDeferred<Unit>? = null
    private var hasRequested = false

    /** Call from onCreate; Android requires registration before the activity starts. */
    fun attach(activity: ComponentActivity) {
        this.activity = activity
        launcher = activity.registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) {
            hasRequested = true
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
    )

    override suspend fun request(): PermissionState {
        val launcher = launcher ?: return current()
        val request = pendingRequest ?: CompletableDeferred<Unit>().also {
            pendingRequest = it
            launcher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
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

    private fun completeRequest() {
        pendingRequest?.complete(Unit)
        pendingRequest = null
    }

    private fun status(permission: String): PermissionStatus = when {
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ->
            PermissionStatus.Granted
        // Android gives the same answer before the first request, hence the flag.
        hasRequested && activity?.shouldShowRequestPermissionRationale(permission) == false ->
            PermissionStatus.PermanentlyDenied
        else -> PermissionStatus.Denied
    }
}
