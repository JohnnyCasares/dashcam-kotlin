package dev.dashcam.poc.data

import dev.dashcam.poc.domain.ClipFigures

/** Measures the clips of one trip from the times of their pictures. Not thread-safe. */
internal class ClipMeter(
    private val tripId: Long,
    private val nowMs: () -> Long,
    private val onFinished: (ClipFigures) -> Unit,
) {
    private var clip: Any? = null
    private var number = 0
    private var startUs = 0L
    private var lastUs = 0L
    private var gapBeforeUs: Long? = null
    private var firstArrivedMs = 0L
    private var lastArrivedMs = 0L
    private var pictures = 0
    private var longPauses = 0
    private var longestPauseUs = 0L

    /** [timeUs] counts from the start of the trip. Another [clip] than before finishes that one. */
    fun picture(clip: Any, timeUs: Long) {
        if (clip !== this.clip) {
            val gapUs = if (this.clip == null) null else timeUs - lastUs
            finish()
            begin(clip, timeUs, gapUs)
        } else {
            val pauseUs = timeUs - lastUs
            if (pauseUs > LONG_PAUSE_US) longPauses++
            if (pauseUs > longestPauseUs) longestPauseUs = pauseUs
        }
        lastUs = timeUs
        lastArrivedMs = nowMs()
        pictures++
    }

    /** Nothing more comes. */
    fun finish() {
        if (clip == null) return
        clip = null
        onFinished(
            ClipFigures(
                tripId = tripId,
                number = number,
                startMs = startUs / US_PER_MS,
                lengthMs = (lastUs - startUs) / US_PER_MS,
                clockMs = lastArrivedMs - firstArrivedMs,
                gapBeforeMs = gapBeforeUs?.div(US_PER_MS),
                pictures = pictures,
                longPauses = longPauses,
                longestPauseMs = longestPauseUs / US_PER_MS,
            ),
        )
    }

    private fun begin(clip: Any, timeUs: Long, gapUs: Long?) {
        this.clip = clip
        number++
        startUs = timeUs
        gapBeforeUs = gapUs
        firstArrivedMs = nowMs()
        pictures = 0
        longPauses = 0
        longestPauseUs = 0
    }

    private companion object {
        const val US_PER_MS = 1_000
        const val LONG_PAUSE_US = 100_000L
    }
}
