package dev.dashcam.poc.recording

import dev.dashcam.poc.domain.BackgroundCapture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** Lets recordings continue in the background by running [RecordingService] meanwhile. */
class ServiceBackgroundCapture(private val launcher: ServiceLauncher) : BackgroundCapture {

    interface ServiceLauncher {
        /** The service passes [token] on to [isAwaited] and [onServiceStarted]. False if refused. */
        fun start(token: Int, withAudio: Boolean): Boolean

        fun stop()
    }

    private class PendingStart(val token: Int) {
        val isForeground = CompletableDeferred<Boolean>()
    }

    private var lastToken = 0
    private var pendingStart: PendingStart? = null

    override suspend fun acquire(withAudio: Boolean): Boolean {
        val start = PendingStart(++lastToken)
        pendingStart = start
        val isRunning = launcher.start(start.token, withAudio) &&
            withTimeoutOrNull(START_TIMEOUT) { start.isForeground.await() } == true
        if (pendingStart === start) pendingStart = null
        if (!isRunning) release()
        return isRunning
    }

    override fun release() = launcher.stop()

    /** False if the request with this [token] was given up, so the service came too late. */
    fun isAwaited(token: Int): Boolean = pendingStart?.token == token

    fun onServiceStarted(token: Int, isForeground: Boolean) {
        if (isAwaited(token)) pendingStart?.isForeground?.complete(isForeground)
    }

    private companion object {
        val START_TIMEOUT = 2.seconds
    }
}
