package dev.dashcam.poc.presentation

import androidx.compose.runtime.Composable
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.FinishedLogs
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.Trip
import dev.dashcam.poc.domain.TripTrack
import kotlinx.coroutines.flow.StateFlow

/** Where the pages of an extension can lead. */
class ExtensionNavigation(
    val onClose: () -> Unit,
    val onOpenSettings: () -> Unit,
    /** Plays the video from there; Back returns to the pages as they were. */
    val onOpenClip: (clipId: String, startMs: Long) -> Unit,
)

/** The running app, for the background work of an extension. */
interface ExtensionHost {
    /** Calls [AppExtension.start] if that has not happened yet, without showing anything. Only on the main thread. */
    fun startExtension()
}

/** What a build can add: a first section of Settings with pages of its own, and a line to every video. */
interface AppExtension {
    /** Videos in use elsewhere in the app, null while not known. See [dev.dashcam.poc.domain.VideoCleanup]. */
    val neededVideos: StateFlow<Set<String>?>

    /** The last sentence of the text that asks for the permissions. */
    val permissionNote: String

    /** Says instead that the trip log stays on this phone, where the user turns it on. Null keeps the usual sentence. */
    val tripLogNote: String? get() = null

    /** True while its pages want to be opened, after [onLink]. Showing [Pages] ends it. */
    val wantsToOpen: StateFlow<Boolean>

    /**
     * Called once, before anything else. Must return quickly: the app is being opened to record. [phoneLogs] are about
     * battery and heat.
     */
    fun start(
        repository: RecordingRepository,
        session: StateFlow<SessionState>,
        settings: StateFlow<AppSettings>,
        tripLogs: FinishedLogs<TripTrack>,
        phoneLogs: FinishedLogs<String>,
        impactLogs: FinishedLogs<String>,
    )

    /** The app was opened with [link], for example from a notification of the extension. */
    fun onLink(link: String)

    fun onGalleryOpened()

    /** What else to know before these videos are deleted by hand, or null. */
    fun deletionNote(clips: List<Recording>): String?

    /** The user has deleted this video, and it is gone. */
    fun onDeleted(clip: Recording)

    @Composable
    fun Section(onOpen: () -> Unit)

    /** Fills the screen on top of the main pages, and handles Back itself. */
    @Composable
    fun Pages(platformViews: PlatformViews, recordingBar: @Composable () -> Unit, navigation: ExtensionNavigation)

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
