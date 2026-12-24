package dev.dashcam.poc.presentation.settings

import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import dev.dashcam.poc.domain.SettingsRepository
import dev.dashcam.poc.domain.TripLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class TripLogProblem {
    /** The user wanted the log, but did not allow the location, so it stayed off. */
    Refused,
    NotAllowed,
    Approximate,

    /** For the whole phone. */
    TurnedOff,
}

data class TripLogSettingUiState(
    val isOn: Boolean,
    /** Nothing is asked or changed before the user has read what the log is. */
    val isExplained: Boolean,
    val problem: TripLogProblem?,
    /** Android no longer asks the user, who has to go there instead. */
    val needsPhoneSettings: Boolean,
)

/** Turns the trip log on or off. It only goes on with the permission, and after an explanation. */
internal class TripLogSwitch(
    private val settings: SettingsRepository,
    private val permissions: PermissionGateway,
    private val logger: TripLogger,
) {
    data class Progress(val isExplained: Boolean = false, val wasRefused: Boolean = false)

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    /** The user was sent to the phone's settings to allow the location. */
    private var isWaitingForAccess = false

    suspend fun set(isOn: Boolean) {
        isWaitingForAccess = false
        _progress.value = Progress(isExplained = isOn)
        if (!isOn) settings.setLogTrips(false)
    }

    fun cancel() {
        _progress.value = Progress()
    }

    /** The user has read the explanation and agrees. */
    suspend fun confirm() {
        _progress.value = Progress()
        if (permissions.current().location == PermissionStatus.Denied) request() else turnOnIfAllowed()
    }

    /** Also for the precise location, if only the approximate one is allowed. */
    suspend fun allowAccess() {
        if (missingStatus(permissions.current()) == PermissionStatus.PermanentlyDenied) {
            isWaitingForAccess = true
            permissions.openAppSettings()
        } else {
            request()
        }
    }

    /** Call when the app is in front again. */
    suspend fun onReturn() {
        logger.refreshAccess()
        val wasWaiting = isWaitingForAccess
        isWaitingForAccess = false
        if (wasWaiting && !settings.settings.value.logTrips) turnOnIfAllowed()
    }

    private suspend fun request() {
        permissions.request(setOf(AppPermission.Location))
        logger.refreshAccess()
        turnOnIfAllowed()
    }

    private suspend fun turnOnIfAllowed() {
        val isAllowed = permissions.current().location == PermissionStatus.Granted
        _progress.value = Progress(wasRefused = !isAllowed)
        if (isAllowed) settings.setLogTrips(true)
    }

    companion object {
        fun toUiState(
            settings: AppSettings,
            progress: Progress,
            permissions: PermissionState,
            isPhoneLocationOn: Boolean,
        ): TripLogSettingUiState {
            val isAllowed = permissions.location == PermissionStatus.Granted
            return TripLogSettingUiState(
                isOn = settings.logTrips,
                isExplained = progress.isExplained,
                problem = when {
                    !settings.logTrips -> TripLogProblem.Refused.takeIf { progress.wasRefused && !isAllowed }
                    !isAllowed -> TripLogProblem.NotAllowed
                    !isPhoneLocationOn -> TripLogProblem.TurnedOff
                    permissions.preciseLocation != PermissionStatus.Granted -> TripLogProblem.Approximate
                    else -> null
                },
                needsPhoneSettings = missingStatus(permissions) == PermissionStatus.PermanentlyDenied,
            )
        }

        private fun missingStatus(permissions: PermissionState) =
            if (permissions.location == PermissionStatus.Granted) permissions.preciseLocation else permissions.location
    }
}
