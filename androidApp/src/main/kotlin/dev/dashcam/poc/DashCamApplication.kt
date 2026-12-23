package dev.dashcam.poc

import android.app.Application
import dev.dashcam.poc.data.SplitOverrides
import dev.dashcam.poc.domain.RecordingLimits
import kotlin.time.Clock

class DashCamApplication : Application() {
    /** Null until the user opens the app; only then can there be anything to record. */
    var container: AppContainer? = null
        private set

    /** The first caller's values apply for the life of the process. */
    fun container(limits: RecordingLimits, splitOverrides: SplitOverrides, cleanupClock: Clock): AppContainer =
        container ?: AppContainer(this, limits, splitOverrides, cleanupClock).also { container = it }
}
