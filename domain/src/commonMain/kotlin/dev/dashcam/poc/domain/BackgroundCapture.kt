package dev.dashcam.poc.domain

/** Lets a recording continue while the app is not visible, where the platform permits it. */
interface BackgroundCapture {
    /**
     * Call while the app is visible, before recording. False means that the recording must stop
     * when the app is left.
     */
    suspend fun acquire(withAudio: Boolean): Boolean

    /**
     * Idempotent. The platform may end the process soon afterwards, so everything worth keeping
     * must be saved first.
     */
    fun release()
}
