package dev.dashcam.poc

import android.app.Application
import dev.dashcam.poc.domain.RecordingLimits

class DashCamApplication : Application() {
    /** Null until the user opens the app; only then can there be anything to record. */
    var container: AppContainer? = null
        private set

    /** The first caller's [limits] apply for the life of the process. */
    fun container(limits: RecordingLimits): AppContainer =
        container ?: AppContainer(this, limits).also { container = it }
}
