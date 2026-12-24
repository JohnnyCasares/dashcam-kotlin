package dev.dashcam.poc

import android.app.Application
import dev.dashcam.poc.data.SplitOverrides
import dev.dashcam.poc.domain.RecordingLimits
import dev.dashcam.poc.presentation.ExtensionHost
import kotlin.time.Clock

class DashCamApplication : Application(), ExtensionHost {
    /** Null until the user opens the app, or an extension works in the background. */
    var container: AppContainer? = null
        private set

    /** The first caller's values apply for the life of the process. */
    fun container(limits: RecordingLimits, splitOverrides: SplitOverrides, cleanupClock: Clock): AppContainer =
        container ?: AppContainer(this, limits, splitOverrides, cleanupClock).also { container = it }

    override fun startExtension() {
        container(RecordingLimits(), SplitOverrides(), Clock.System)
    }
}
