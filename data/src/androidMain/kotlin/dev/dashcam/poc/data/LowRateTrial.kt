package dev.dashcam.poc.data

import dev.dashcam.poc.domain.RateObstacle

/**
 * Whether [cameraIds], one camera or two together, can be asked for fewer pictures. This is given up only if the normal
 * rate worked where the low one did not: a slow or broken camera is no reason. If it cost a recording, that is
 * remembered in [failures], and otherwise until the next launch.
 */
internal class LowRateTrial(private val cameraIds: List<String>, private val failures: LowRateFailures) {
    private enum class Failure { Doubtful, Certain }

    /** Of the last opening with the low rate, until the normal one has shown whether the rate was the reason. */
    private var failure: Failure? = null
    private var doubts = 0
    private var isGivenUp = cameraIds in failures

    /** The camera was opened with the normal rate only because it was too slow with the low one. */
    private var isPutOff = false

    val obstacle: RateObstacle?
        get() = when {
            isGivenUp -> RateObstacle.DoesNotWork
            isPutOff -> RateObstacle.SlowStart
            else -> null
        }

    val isWanted get() = !isGivenUp && failure == null

    /** Not [isCertain] is what can also happen to a camera that is only slow. */
    fun onOpeningFailed(isCertain: Boolean) {
        failure = if (isCertain) Failure.Certain else Failure.Doubtful
    }

    /** Only opened: nothing is proven before [onPictures]. */
    fun onLowOpened() {
        isPutOff = false
    }

    fun onNormalOpened() {
        when (failure) {
            Failure.Certain -> isGivenUp = true
            Failure.Doubtful -> if (++doubts >= MOST_DOUBTS) isGivenUp = true else isPutOff = true
            null -> Unit
        }
        failure = null
    }

    fun onNormalFailed() {
        failure = null
    }

    /** The low rate really recorded. */
    fun onPictures() {
        doubts = 0
    }

    /** A camera can accept the low rate, say that it is open, and then deliver nothing. */
    fun onNoPictures() {
        isGivenUp = true
        failures.add(cameraIds)
    }

    /** The user wants it to be tried again. */
    fun tryAnew() {
        failure = null
        doubts = 0
        isGivenUp = false
        isPutOff = false
        failures.remove(cameraIds)
    }

    private companion object {
        const val MOST_DOUBTS = 2
    }
}
