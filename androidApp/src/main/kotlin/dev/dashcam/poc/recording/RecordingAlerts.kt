package dev.dashcam.poc.recording

import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.presentation.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Tells a user who is in another app that the recording ended without them asking for it. */
class RecordingAlerts(
    session: StateFlow<SessionState>,
    private val display: AlertDisplay,
    scope: CoroutineScope,
) {
    interface AlertDisplay {
        fun showAlert(text: String)
        fun cancelAlert()
    }

    private var isAppVisible = false

    init {
        scope.launch {
            var previous: Notice? = null
            session.map { it.notice }.distinctUntilChanged().collect { notice ->
                // Leaving the app can be the reason, and this may hear of the leaving only afterwards.
                yield()
                if (!isAppVisible && notice != null && isUnexpectedEnd(notice)) {
                    display.showAlert(Strings.notice(notice))
                } else if (previous is Notice.SavedLater) {
                    // It asked the user to do something that is no longer needed.
                    display.cancelAlert()
                }
                previous = notice
            }
        }
    }

    /** The app shows the same text itself, so opening it removes the alert. */
    fun setAppVisible(visible: Boolean) {
        isAppVisible = visible
        if (visible) display.cancelAlert()
    }

    private fun isUnexpectedEnd(notice: Notice): Boolean = when (notice) {
        is Notice.Saved -> notice.reason != StopReason.User
        is Notice.NotSaved -> notice.reason != StopReason.User
        is Notice.SavedLater -> true
        is Notice.StorageLowCannotStart,
        is Notice.StorageUnavailable,
        Notice.StartedAgain,
        is Notice.FrontCameraOff,
        is Notice.BothCamerasAgain,
        is Notice.StartCancelled,
        -> false
    }
}
