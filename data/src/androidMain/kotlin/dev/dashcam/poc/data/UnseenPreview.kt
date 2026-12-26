package dev.dashcam.poc.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** Calls [hide] when nobody has seen the preview for a while. Going back and forth between apps is no reason. */
internal class UnseenPreview(private val scope: CoroutineScope, private val hide: () -> Unit) {
    private var isAppVisible = true
    private var waiting: Job? = null

    fun setAppVisible(isVisible: Boolean) {
        isAppVisible = isVisible
        waitAgain()
    }

    /** Its camera can have been opened long after the app was left, and has a preview again. */
    fun onRecordingStarted() = waitAgain()

    private fun waitAgain() {
        waiting?.cancel()
        if (isAppVisible) return
        waiting = scope.launch {
            delay(PATIENCE)
            hide()
        }
    }

    private companion object {
        val PATIENCE = 10.seconds
    }
}
