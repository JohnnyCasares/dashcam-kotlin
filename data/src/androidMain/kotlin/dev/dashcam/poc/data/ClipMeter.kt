package dev.dashcam.poc.data

import dev.dashcam.poc.domain.ClipFigures

/**
 * Measures the clips of one recording from the times of their pictures. The recording can go on where another one of
 * the same trip has ended: [before] measured that one, and between the two only the phone's clock tells how long it
 * took. Not thread-safe.
 */
internal class ClipMeter(
    private val tripId: Long,
    private val nowMs: () -> Long,
    before: ClipMeter? = null,
    private val onFinished: (ClipFigures) -> Unit,
) {
    /** Another trip has nothing to do with this one. */
    private var before: ClipMeter? = before?.takeIf { it.tripId == tripId && it.tripStartedMs != null }

    /** By the phone's clock. Null before the first picture. */
    private var tripStartedMs: Long? = this.before?.tripStartedMs

    /** By the same clock. */
    private var recordingStartedMs: Long? = null
    private var clip: Any? = null
    private var number: Int = this.before?.number ?: 0
    private var startUs = 0L
    private var lastUs = 0L
    private var gapBeforeUs: Long? = null
    private var firstArrivedMs = 0L

    /**
     * When the first picture of the clip was due. It can arrive late, because CameraX holds it back until there is
     * sound, so all of them are looked at.
     */
    private var clipStartedMs = 0L
    private var lastArrivedMs: Long = this.before?.lastArrivedMs ?: 0L
    private var pictures = 0
    private var longPauses = 0
    private var longestPauseUs = 0L

    /** [timeUs] counts from the start of the recording. Another [clip] than before finishes that one. */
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
        clipStartedMs = minOf(clipStartedMs, lastArrivedMs - (timeUs - startUs) / US_PER_MS)
        pictures++
    }

    /** Nothing more comes. */
    fun finish() {
        if (clip == null) return
        clip = null
        val recordingBeganMs = recordingStartedMs ?: (clipStartedMs - startUs / US_PER_MS)
        recordingStartedMs = recordingBeganMs
        val tripBeganMs = tripStartedMs ?: recordingBeganMs
        tripStartedMs = tripBeganMs
        val gapMs = before?.let { clipStartedMs - it.lastArrivedMs } ?: gapBeforeUs?.div(US_PER_MS)
        before = null
        onFinished(
            ClipFigures(
                tripId = tripId,
                number = number,
                startMs = recordingBeganMs - tripBeganMs + startUs / US_PER_MS,
                lengthMs = (lastUs - startUs) / US_PER_MS,
                clockMs = lastArrivedMs - firstArrivedMs,
                gapBeforeMs = gapMs,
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
        clipStartedMs = firstArrivedMs
        pictures = 0
        longPauses = 0
        longestPauseUs = 0
    }

    private companion object {
        const val US_PER_MS = 1_000
        const val LONG_PAUSE_US = 100_000L
    }
}
