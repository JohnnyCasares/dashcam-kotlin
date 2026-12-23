package dev.dashcam.poc

import android.app.Application
import dev.dashcam.poc.domain.RecordingLimits

class DashCamApplication : Application() {
    private var container: AppContainer? = null

    /** The first caller's [limits] apply for the life of the process. */
    fun container(limits: RecordingLimits): AppContainer =
        container ?: AppContainer(this, limits).also { container = it }
}
