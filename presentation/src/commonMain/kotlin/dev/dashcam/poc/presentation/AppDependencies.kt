package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.CameraCapabilities
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.CoolState
import dev.dashcam.poc.domain.Moment
import dev.dashcam.poc.domain.ImpactLogs
import dev.dashcam.poc.domain.MomentKeeper
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PhoneLogs
import dev.dashcam.poc.domain.RecordingLimits
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.SettingsRepository
import dev.dashcam.poc.domain.TripLogger
import dev.dashcam.poc.domain.TripLogs
import dev.dashcam.poc.domain.VideoCleanup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** What the platform's composition root hands to the shared UI. */
class AppDependencies(
    val session: RecordingSession,
    val repository: RecordingRepository,
    val cleanup: VideoCleanup,
    val settings: SettingsRepository,
    val capabilities: CameraCapabilities,
    val permissions: PermissionGateway,
    val limits: RecordingLimits,
    val tripLogger: TripLogger,
    val tripLogs: TripLogs,
    val phoneLogs: PhoneLogs,
    val impactLogs: ImpactLogs,
    val momentKeeper: MomentKeeper,
    /** The saved moments of each trip, oldest first. */
    val moments: Flow<Map<Long, List<Moment>>>,
    /** How hot the phone is, or null if nothing is known. */
    val cool: StateFlow<CoolState?>,
    /** The same as far as something may be done about it: normal if cool mode is off. */
    val coolStep: StateFlow<CoolLevel>,
    /** A screen reader is on that reads what the finger touches. */
    val isExploredByTouch: () -> Boolean,
    val extension: AppExtension? = null,
)
