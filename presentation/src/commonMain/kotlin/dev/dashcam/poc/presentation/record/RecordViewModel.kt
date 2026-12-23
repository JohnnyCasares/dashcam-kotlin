package dev.dashcam.poc.presentation.record

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.StopReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

sealed interface RecordUiState {
    data class NeedsPermission(val permanent: Boolean) : RecordUiState
    data class Camera(val phase: Phase, val notice: Notice?, val micMissing: Boolean) : RecordUiState
}

class RecordViewModel(
    private val session: RecordingSession,
    private val permissions: PermissionGateway,
) : ViewModel() {

    private val permissionState = MutableStateFlow(permissions.current())
    private var visible = false

    val uiState: StateFlow<RecordUiState> = combine(session.state, permissionState, ::toUiState)
        .stateIn(viewModelScope, SharingStarted.Eagerly, toUiState(session.state.value, permissionState.value))

    init {
        viewModelScope.launch {
            session.state.map { it.notice }.distinctUntilChanged().collectLatest { notice ->
                if (notice == Notice.Saved(StopReason.User)) {
                    delay(SAVED_NOTICE_DURATION)
                    session.dismissNotice()
                }
            }
        }
    }

    fun onVisibleChanged(isVisible: Boolean) {
        visible = isVisible
        updateCameraWanted()
    }

    /** The user can change permissions in the system settings and come back. */
    fun refreshPermissions() = onPermissions(permissions.current())

    /** Everything at once, so that nothing has to be asked while driving. */
    fun requestPermissions() = request(AppPermission.entries.toSet())

    fun openSettings() = permissions.openAppSettings()

    fun enableSound() {
        when (permissionState.value.microphone) {
            PermissionStatus.Granted -> Unit
            PermissionStatus.Denied -> request(setOf(AppPermission.Microphone))
            PermissionStatus.PermanentlyDenied -> openSettings()
        }
    }

    fun onRecordButton() {
        if (session.state.value.phase is Phase.Recording) {
            session.stop()
        } else {
            session.start(withAudio = permissionState.value.microphone == PermissionStatus.Granted)
        }
    }

    fun retryCamera() = session.retry()

    fun dismissNotice() = session.dismissNotice()

    private fun request(wanted: Set<AppPermission>) {
        viewModelScope.launch { onPermissions(permissions.request(wanted)) }
    }

    private fun onPermissions(state: PermissionState) {
        permissionState.value = state
        updateCameraWanted()
    }

    private fun updateCameraWanted() {
        session.setCameraWanted(visible && permissionState.value.camera == PermissionStatus.Granted)
    }

    private fun toUiState(session: SessionState, permissions: PermissionState): RecordUiState =
        if (permissions.camera == PermissionStatus.Granted) {
            RecordUiState.Camera(
                phase = session.phase,
                notice = session.notice,
                micMissing = permissions.microphone != PermissionStatus.Granted,
            )
        } else {
            RecordUiState.NeedsPermission(
                permanent = permissions.camera == PermissionStatus.PermanentlyDenied,
            )
        }

    private companion object {
        val SAVED_NOTICE_DURATION = 4.seconds
    }
}
