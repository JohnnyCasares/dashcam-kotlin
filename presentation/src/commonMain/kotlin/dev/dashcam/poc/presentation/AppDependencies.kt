package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.CameraCapabilities
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PhoneLogs
import dev.dashcam.poc.domain.RecordingLimits
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.SettingsRepository
import dev.dashcam.poc.domain.TripLogger
import dev.dashcam.poc.domain.TripLogs
import dev.dashcam.poc.domain.VideoCleanup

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
    val extension: AppExtension? = null,
)
