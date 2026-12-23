package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PermissionStatus
import dev.dashcam.poc.domain.SettingsRepository

/** Turns sound on or off. It only goes on with the permission, so that "on" is never an empty promise. */
internal class SoundSwitch(
    private val settings: SettingsRepository,
    private val permissions: PermissionGateway,
) {
    /** The user was sent to the phone's settings to allow the microphone. */
    private var isWaitingForAccess = false

    suspend fun set(isOn: Boolean) {
        isWaitingForAccess = false
        if (!isOn || hasAccess() || askForAccess()) settings.setRecordSound(isOn)
    }

    /** Call when the app is in front again. */
    suspend fun onReturn() {
        val wasWaiting = isWaitingForAccess
        isWaitingForAccess = false
        if (wasWaiting && hasAccess()) settings.setRecordSound(true)
    }

    private fun hasAccess() = permissions.current().microphone == PermissionStatus.Granted

    private suspend fun askForAccess(): Boolean {
        if (permissions.current().microphone == PermissionStatus.PermanentlyDenied) {
            isWaitingForAccess = true
            permissions.openAppSettings()
            return false
        }
        return permissions.request(setOf(AppPermission.Microphone)).microphone == PermissionStatus.Granted
    }
}
