package dev.dashcam.poc.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.isBusy
import dev.dashcam.poc.presentation.AppDependencies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class QualityOption(
    val quality: VideoQuality,
    val isSelected: Boolean,
    val isSupported: Boolean,
    /** How much more can be recorded; null if the free space is unknown. */
    val roomMs: Long?,
)

data class SettingsUiState(
    val qualities: List<QualityOption>,
    val appliesToNextRecording: Boolean,
    val notificationsOff: Boolean,
)

class SettingsViewModel(private val dependencies: AppDependencies) : ViewModel() {

    /** What has to be asked for, rather than observed. */
    private data class PhoneState(
        val permissions: PermissionState,
        val supportedQualities: Set<VideoQuality> = VideoQuality.entries.toSet(),
        val freeBytes: Long? = null,
    )

    private val permissions = dependencies.permissions
    private val phone = MutableStateFlow(PhoneState(permissions.current()))

    val uiState: StateFlow<SettingsUiState> =
        combine(dependencies.settings.settings, dependencies.session.state, phone, ::toUiState).stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            toUiState(dependencies.settings.settings.value, dependencies.session.state.value, phone.value),
        )

    /** Call whenever the page appears: space and permissions change outside the app. */
    fun refresh() {
        phone.update { it.copy(permissions = permissions.current()) }
        viewModelScope.launch {
            val freeBytes = try {
                dependencies.repository.freeBytes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            phone.update { it.copy(freeBytes = freeBytes) }
        }
        viewModelScope.launch {
            val supported = dependencies.capabilities.supportedQualities()
            phone.update { it.copy(supportedQualities = supported) }
        }
    }

    fun selectQuality(quality: VideoQuality) {
        viewModelScope.launch { dependencies.settings.setVideoQuality(quality) }
    }

    fun turnOnNotifications() {
        if (phone.value.permissions.notifications == PermissionStatus.PermanentlyDenied) {
            permissions.openAppSettings()
            return
        }
        viewModelScope.launch {
            val answer = permissions.request(setOf(AppPermission.Notifications))
            phone.update { it.copy(permissions = answer) }
        }
    }

    private fun toUiState(settings: AppSettings, session: SessionState, phone: PhoneState) = SettingsUiState(
        qualities = VideoQuality.entries.map { quality ->
            QualityOption(
                quality = quality,
                isSelected = quality == settings.videoQuality,
                isSupported = quality in phone.supportedQualities,
                roomMs = phone.freeBytes?.let { roomMs(it, quality) },
            )
        },
        appliesToNextRecording = session.phase.isBusy,
        notificationsOff = phone.permissions.notifications != PermissionStatus.Granted,
    )

    private fun roomMs(freeBytes: Long, quality: VideoQuality): Long {
        val usableBytes = (freeBytes - dependencies.limits.minFreeToContinue).coerceAtLeast(0)
        return (usableBytes.toDouble() / quality.bytesPerHour * MS_PER_HOUR).toLong()
    }

    private companion object {
        const val MS_PER_HOUR = 3_600_000
    }
}
