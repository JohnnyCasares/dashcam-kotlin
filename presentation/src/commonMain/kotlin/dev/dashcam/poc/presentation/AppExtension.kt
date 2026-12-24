package dev.dashcam.poc.presentation

import androidx.compose.runtime.Composable
import dev.dashcam.poc.domain.FinishedTripLogs
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.Trip
import kotlinx.coroutines.flow.StateFlow

/** What a build can add: a first section of Settings with pages of its own, and a line to every video. */
interface AppExtension {
    /** Videos in use elsewhere in the app, null while not known. See [dev.dashcam.poc.domain.VideoCleanup]. */
    val neededVideos: StateFlow<Set<String>?>

    /** The last sentence of the text that asks for the permissions. */
    val permissionNote: String

    /** Called once, before anything else. Must return quickly: the app is being opened to record. */
    fun start(repository: RecordingRepository, session: StateFlow<SessionState>, tripLogs: FinishedTripLogs)

    fun onGalleryOpened()

    /** What else to know before these videos are deleted by hand, or null. */
    fun deletionNote(clips: List<Recording>): String?

    /** The user has deleted this video, and it is gone. */
    fun onDeleted(clip: Recording)

    @Composable
    fun Section(onOpen: () -> Unit)

    /** Fills the screen on top of the main pages, and handles Back itself. */
    @Composable
    fun Pages(platformViews: PlatformViews, recordingBar: @Composable () -> Unit, onClose: () -> Unit)

    /** Below a clip, on its card and in the player. */
    @Composable
    fun ClipLine(clip: Recording, onOpenPages: () -> Unit)

    /** Below a trip of several clips, in the gallery. */
    @Composable
    fun TripSummary(trip: Trip)

    /** Above the clips of a trip. */
    @Composable
    fun TripLine(trip: Trip, onOpenPages: () -> Unit)
}
