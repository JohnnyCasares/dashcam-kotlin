package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.RecordingSession

/** What the platform's composition root hands to the shared UI. */
class AppDependencies(
    val session: RecordingSession,
    val repository: RecordingRepository,
    val permissions: PermissionGateway,
)
