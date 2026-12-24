package dev.dashcam.poc.domain

enum class AppPermission { Camera, Microphone, Notifications, Location }

enum class PermissionStatus { Granted, Denied, PermanentlyDenied }

data class PermissionState(
    val camera: PermissionStatus,
    val microphone: PermissionStatus,
    /** Granted where the platform needs no permission. */
    val notifications: PermissionStatus,
    /** While the app is used; granted also if the user allows only an approximate one. */
    val location: PermissionStatus,
    val preciseLocation: PermissionStatus,
)

interface PermissionGateway {
    /** Never [PermissionStatus.PermanentlyDenied] before a [request] for that permission. */
    fun current(): PermissionState

    suspend fun request(permissions: Set<AppPermission>): PermissionState

    fun openAppSettings()
}
