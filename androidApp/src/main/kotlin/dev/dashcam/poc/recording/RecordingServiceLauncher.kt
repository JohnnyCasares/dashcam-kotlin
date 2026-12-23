package dev.dashcam.poc.recording

import android.content.Context
import android.util.Log

class RecordingServiceLauncher(private val context: Context) : ServiceBackgroundCapture.ServiceLauncher {
    /**
     * The app is visible, so startForegroundService is not needed; it would crash the app if the
     * service then could not enter the foreground.
     */
    override fun start(token: Int, withAudio: Boolean): Boolean = try {
        context.startService(RecordingService.startIntent(context, token, withAudio)) != null
    } catch (e: RuntimeException) {
        Log.w(TAG, "Cannot start the recording service", e)
        false
    }

    override fun stop() {
        context.stopService(RecordingService.intent(context))
    }

    private companion object {
        const val TAG = "DashCamService"
    }
}
