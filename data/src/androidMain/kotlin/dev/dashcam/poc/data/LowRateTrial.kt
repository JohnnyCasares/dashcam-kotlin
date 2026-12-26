package dev.dashcam.poc.data

/**
 * Whether one camera, or two together, can be asked for fewer pictures. Until the next launch this is given up only
 * if the normal rate worked where the low one did not: a slow or broken camera is no reason.
 */
internal class LowRateTrial {
    private enum class Failure { Doubtful, Certain }

    /** Of the last opening with the low rate, until the normal one has shown whether the rate was the reason. */
    private var failure: Failure? = null
    private var doubts = 0

    var isGivenUp = false
        private set

    val isWanted get() = !isGivenUp && failure == null

    /** Not [isCertain] is what can also happen to a camera that is only slow. */
    fun onOpeningFailed(isCertain: Boolean) {
        failure = if (isCertain) Failure.Certain else Failure.Doubtful
    }

    fun onNormalOpened() {
        when (failure) {
            Failure.Certain -> isGivenUp = true
            Failure.Doubtful -> if (++doubts >= MOST_DOUBTS) isGivenUp = true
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
    }

    private companion object {
        const val MOST_DOUBTS = 2
    }
}
