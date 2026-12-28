package dev.dashcam.poc.domain

data class SessionState(
    val phase: Phase = Phase.CameraOff,
    val notice: Notice? = null,
    /** Null until the camera is ready. */
    val zoom: ZoomState? = null,
    /** Null unless a trip is being recorded or saved. */
    val currentTripId: Long? = null,
    /**
     * Where the recording of [currentTripId] began. Later than the trip itself if it has started again. While
     * [isStartingAgain], where the recording before ended.
     */
    val recordingStartMs: Long? = null,
    /** The user has chosen that this recording is not split. */
    val isOneFile: Boolean = false,
    /** In [Phase.Starting]: why the trip, which was already being recorded, goes on with another recording. */
    val restart: Restart? = null,
    /** What this trip had recorded before the present recording. */
    val earlierMs: Long = 0,
    /** The trip began with both cameras, and goes on with the rear one because the phone was very hot. */
    val isFrontCameraOff: Boolean = false,
    /** Null unless a hot phone changes how many pictures are recorded. */
    val coolRate: CoolRate? = null,
) {
    val isStartingAgain: Boolean get() = restart != null

    /** While a recording starts again, the car goes on. */
    val isTripGoingOn: Boolean get() = phase is Phase.Recording || isStartingAgain

    /** How much of this trip is recorded. */
    val tripMs: Long get() = earlierMs + phase.recordedMs

    /** "Record" was pressed before the camera was ready. */
    val isWaitingForCamera: Boolean
        get() = phase == Phase.Starting && zoom == null && !isStartingAgain

    val canStop: Boolean
        get() = phase is Phase.Recording || isStartingAgain || isWaitingForCamera
}

enum class Restart {
    /** The camera delivered none at the lower picture rate. */
    NoPictures,

    /** The phone is very hot, so only the rear camera goes on. */
    VeryHot,
}

/** Fewer pictures without the user having chosen them. */
data class CoolRate(
    val perSecond: Int,
    /** False: only from the next recording on. */
    val isUsed: Boolean,
)

sealed interface Phase {
    data object CameraOff : Phase
    data object Opening : Phase
    data object Ready : Phase
    data object Starting : Phase
    data class Recording(
        val elapsedMs: Long,
        /** Can change while recording, for example when a phone call takes the microphone. */
        val sound: Sound,
        /** False: the recording stops, and is saved, when the app is left. */
        val continuesInBackground: Boolean,
    ) : Phase

    data class Stopping(val reason: StopReason, val elapsedMs: Long) : Phase
    data class Failed(val problem: CameraProblem) : Phase
}

/** How much the present recording has. */
val Phase.recordedMs: Long
    get() = when (this) {
        is Phase.Recording -> elapsedMs
        is Phase.Stopping -> elapsedMs
        else -> 0
    }

/** True from the start request until the file is saved. */
val Phase.isBusy: Boolean
    get() = this is Phase.Starting || this is Phase.Recording || this is Phase.Stopping

enum class StopReason { User, Background, LowStorage, CameraLost, Error }

enum class CameraProblem { InUse, Disabled, NoCamera, FrontCamera, Timeout, Unknown }

/** Why deleting old videos cannot make enough room. */
enum class SpaceObstacle { OnlyKeptLeft, TooLittleToGain }

/** What low storage did to the videos. */
data class SpaceReport(
    /** Clips that were deleted to make room for this trip. */
    val deletedClips: Int = 0,
    /** They include clips of this trip itself. */
    val includesThisTrip: Boolean = false,
    val obstacle: SpaceObstacle? = null,
)

sealed interface Notice {
    data class Saved(val reason: StopReason, val space: SpaceReport = SpaceReport()) : Notice

    /** There was no footage to keep. */
    data class NotSaved(val reason: StopReason, val space: SpaceReport = SpaceReport()) : Notice

    /** The footage is safe but not among the videos yet. Becomes [Saved] or [NotSaved] once that is known. */
    data class SavedLater(
        val recordingIds: Set<String>,
        val reason: StopReason,
        /** Other clips of the trip are among the videos already. */
        val isPartlySaved: Boolean = false,
        val space: SpaceReport = SpaceReport(),
    ) : Notice

    data class StorageLowCannotStart(val space: SpaceReport = SpaceReport()) : Notice
    data class StorageUnavailable(val space: SpaceReport = SpaceReport()) : Notice

    /** The camera delivered nothing at the lower picture rate, so the trip goes on with the usual one. */
    data object StartedAgain : Notice

    /** The phone was very hot, so the trip goes on with only the rear camera. */
    data class FrontCameraOff(val missingSeconds: Int) : Notice

    /** The same was tried, but the rear camera did not work alone. */
    data class BothCamerasAgain(val missingSeconds: Int) : Notice

    /** Only worth telling because videos were already deleted for it. */
    data class StartCancelled(val space: SpaceReport) : Notice
}
