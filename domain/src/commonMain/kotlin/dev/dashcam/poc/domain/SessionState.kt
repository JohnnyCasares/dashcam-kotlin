package dev.dashcam.poc.domain

data class SessionState(
    val phase: Phase = Phase.CameraOff,
    val notice: Notice? = null,
)

sealed interface Phase {
    data object CameraOff : Phase
    data object Opening : Phase
    data object Ready : Phase
    data object Starting : Phase
    data class Recording(
        val elapsedMs: Long,
        val hasAudio: Boolean,
        /** False: the recording stops, and is saved, when the app is left. */
        val continuesInBackground: Boolean,
    ) : Phase

    data class Stopping(val reason: StopReason, val elapsedMs: Long) : Phase
    data class Failed(val problem: CameraProblem) : Phase
}

/** True from the start request until the file is saved. */
val Phase.isBusy: Boolean
    get() = this is Phase.Starting || this is Phase.Recording || this is Phase.Stopping

enum class StopReason { User, Background, LowStorage, CameraLost, Error }

enum class CameraProblem { InUse, Disabled, NoCamera, Timeout, Unknown }

sealed interface Notice {
    data class Saved(val reason: StopReason) : Notice
    data class NotSaved(val reason: StopReason) : Notice
    data object StorageLowCannotStart : Notice
    data object StorageUnavailable : Notice
}
