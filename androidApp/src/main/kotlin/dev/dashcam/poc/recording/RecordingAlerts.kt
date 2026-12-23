package dev.dashcam.poc.recording

import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.presentation.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Tells a user who is in another app that the recording ended without them asking for it. */
class RecordingAlerts(
    session: RecordingSession,
    private val notifications: RecordingNotifications,
    scope: CoroutineScope,
) {
    private var isAppVisible = false

    init {
        scope.launch {
            session.state.map { it.notice }.distinctUntilChanged().collect { notice ->
                if (!isAppVisible && notice != null && isUnexpectedEnd(notice)) {
                    notifications.showAlert(Strings.notice(notice))
                }
            }
        }
    }

    /** The app shows the same text itself, so opening it removes the alert. */
    fun setAppVisible(visible: Boolean) {
        isAppVisible = visible
        if (visible) notifications.cancelAlert()
    }

    private fun isUnexpectedEnd(notice: Notice): Boolean = when (notice) {
        is Notice.Saved -> notice.reason != StopReason.User
        is Notice.NotSaved -> notice.reason != StopReason.User
        Notice.StorageLowCannotStart, Notice.StorageUnavailable -> false
    }
}
