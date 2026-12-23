package dev.dashcam.poc.domain

enum class PermissionStatus { Granted, Denied, PermanentlyDenied }

data class PermissionState(
    val camera: PermissionStatus,
    val microphone: PermissionStatus,
)

interface PermissionGateway {
    /** Never [PermissionStatus.PermanentlyDenied] before a [request]. */
    fun current(): PermissionState

    /** Asks for camera and microphone together. */
    suspend fun request(): PermissionState

    fun openAppSettings()
}
