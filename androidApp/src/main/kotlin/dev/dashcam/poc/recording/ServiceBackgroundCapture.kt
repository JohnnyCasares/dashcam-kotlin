package dev.dashcam.poc.recording

import android.content.Context
import android.util.Log
import dev.dashcam.poc.domain.BackgroundCapture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** Lets recordings continue in the background by running [RecordingService] meanwhile. */
class ServiceBackgroundCapture(private val context: Context) : BackgroundCapture {
    private var pendingStart: CompletableDeferred<Boolean>? = null

    override suspend fun acquire(withAudio: Boolean): Boolean {
        val start = CompletableDeferred<Boolean>()
        pendingStart = start
        val isRunning = requestStart(withAudio) && withTimeoutOrNull(START_TIMEOUT) { start.await() } == true
        if (pendingStart === start) pendingStart = null
        if (!isRunning) release()
        return isRunning
    }

    override fun release() {
        context.stopService(RecordingService.intent(context))
    }

    /** Returns whether the service should keep running: false if it failed or came too late. */
    fun onServiceStarted(isForeground: Boolean): Boolean {
        val start = pendingStart ?: return false
        start.complete(isForeground)
        return isForeground
    }

    /**
     * The app is visible, so startForegroundService is not needed; it would crash the app if the
     * service then could not enter the foreground.
     */
    private fun requestStart(withAudio: Boolean): Boolean = try {
        context.startService(RecordingService.startIntent(context, withAudio)) != null
    } catch (e: RuntimeException) {
        Log.w(TAG, "Cannot start the recording service", e)
        false
    }

    private companion object {
        const val TAG = "DashCamService"
        val START_TIMEOUT = 2.seconds
    }
}
