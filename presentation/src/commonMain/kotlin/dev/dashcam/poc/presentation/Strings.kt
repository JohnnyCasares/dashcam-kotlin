package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.StopReason

object Strings {
    const val START_RECORDING = "Start recording"
    const val STOP_RECORDING = "Stop recording"
    const val GALLERY = "Gallery"
    const val STARTING_CAMERA = "Starting camera..."
    const val SAVING = "Saving..."
    const val NO_SOUND = "No sound"
    const val TRY_AGAIN = "Try again"
    const val STOP_BEFORE_LEAVING = "Stop recording before leaving this screen."

    const val PERMISSION_TITLE = "Camera access needed"
    const val PERMISSION_TEXT =
        "DashCam uses the camera to record and the microphone for sound. Videos stay on this phone."
    const val PERMISSION_DENIED_TITLE = "Camera access is turned off"
    const val ALLOW_ACCESS = "Allow access"
    const val OPEN_SETTINGS = "Open settings"

    const val BACK = "Back"
    const val VIDEOS = "Videos"
    const val LOADING = "Loading..."
    const val EMPTY_TITLE = "No videos yet"
    const val EMPTY_TEXT = "Videos you record will appear here"
    const val RECORD = "Record"
    const val DAMAGED = "Can't be played"
    const val PLAYBACK_FAILED = "This video can't be played"
    const val STORAGE_UNAVAILABLE = "Phone storage is not available."

    const val DELETE = "Delete"
    const val CANCEL = "Cancel"
    const val DELETE_TITLE = "Delete this video?"
    const val DELETE_FAILED = "Couldn't delete the video."

    fun deleteVideo(date: String) = "Delete video from $date"

    fun deleteDetails(date: String, duration: String?) =
        listOfNotNull(date, duration).joinToString(", ") + ". This can't be undone."

    fun cameraProblem(problem: CameraProblem) = when (problem) {
        CameraProblem.InUse -> "Another app is using the camera"
        CameraProblem.Disabled -> "The camera is turned off on this phone"
        CameraProblem.NoCamera -> "No back camera found"
        CameraProblem.Timeout, CameraProblem.Unknown -> "The camera stopped working"
    }

    fun notice(notice: Notice) = when (notice) {
        is Notice.Saved -> when (notice.reason) {
            StopReason.User -> "Video saved"
            StopReason.Background -> "Recording stopped when you left the app. Video saved."
            StopReason.LowStorage -> "Storage is almost full. Recording stopped and saved."
            StopReason.CameraLost, StopReason.Error -> "Recording stopped unexpectedly. Video saved."
        }
        is Notice.NotSaved -> "Recording stopped before any video was captured."
        Notice.StorageLowCannotStart -> "Not enough free space. Delete some videos to record."
        Notice.StorageUnavailable -> STORAGE_UNAVAILABLE
    }
}
