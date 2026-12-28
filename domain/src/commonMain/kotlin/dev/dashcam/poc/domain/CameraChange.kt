package dev.dashcam.poc.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Takes a trip from both cameras to the rear one: ends the recording and begins another. If the rear camera does not
 * work alone, both are used again, which is known to have worked. Decides what is tried, in which order and for how
 * long, see docs/PLAN-V12.md; [steps] do it.
 */
internal class CameraChange(private val steps: Steps, private val timeSource: TimeSource) {
    enum class Cameras { Rear, Both }

    interface Steps {
        /** [Signal.Ended] follows. */
        fun endRecording()

        /** Nothing writes to the old recording any more. */
        fun onRecordingEnded()

        /** [Signal.Ready] or [Signal.Failed] follows, if anything. */
        fun open(cameras: Cameras)

        /** The id of the new draft. Throws if the storage does not work. */
        suspend fun record(): String

        /** Also ends what [record] has begun. */
        fun close()
    }

    sealed interface Signal {
        data object Ready : Signal

        /** The recorder tries it in another way by itself. */
        data object Reopens : Signal
        data class Failed(val problem: CameraProblem) : Signal

        /** The first ones. Between them and the last recording, [missing] was not recorded. */
        data class Pictures(
            val draftId: String,
            val durationMs: Long,
            val sound: RecordedSound,
            val missing: Duration,
        ) : Signal

        data class Ended(val draftId: String, val cause: FinishCause) : Signal
    }

    sealed interface Result {
        data class GoesOn(val cameras: Cameras, val pictures: Signal.Pictures) : Result

        /** The old recording did not end, so another one could damage it. */
        data object NotEnded : Result
        data class Over(val reason: StopReason, val problem: CameraProblem? = null) : Result
    }

    private val signals = Channel<Signal>(Channel.UNLIMITED)
    private var problem: CameraProblem? = null

    fun tell(signal: Signal) {
        signals.trySend(signal)
    }

    /** Once. Takes no longer than [LIMIT]. */
    suspend fun run(): Result {
        val begun = timeSource.markNow()
        steps.endRecording()
        val ended = withTimeoutOrNull(END_LIMIT) { awaitEnd() } ?: return Result.NotEnded
        steps.onRecordingEnded()
        if (ended.cause == FinishCause.StorageFull) return Result.Over(StopReason.LowStorage)
        do {
            tryWith(Cameras.Rear) { REAR_LIMIT - begun.elapsedNow() }?.let { return it }
            steps.close()
            delay(PAUSE)
        } while (begun.elapsedNow() < LAST_REAR_START)
        return tryWith(Cameras.Both) { LIMIT - begun.elapsedNow() }
            ?: Result.Over(StopReason.CameraLost, problem ?: CameraProblem.Timeout)
    }

    private suspend fun awaitEnd(): Signal.Ended {
        while (true) (signals.receive() as? Signal.Ended)?.let { return it }
    }

    /** Null if the next thing should be tried. */
    private suspend fun tryWith(cameras: Cameras, timeLeft: () -> Duration): Result? {
        steps.open(cameras)
        if (!isReady(timeLeft)) return null
        val draftId = try {
            withTimeoutOrNull(timeLeft()) { recordPatiently() } ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Result.Over(StopReason.Error)
        }
        while (true) {
            when (val signal = next(timeLeft)) {
                is Signal.Pictures -> if (signal.draftId == draftId) return Result.GoesOn(cameras, signal)
                is Signal.Ended -> when {
                    // That of an earlier try can come late.
                    signal.draftId != draftId -> Unit
                    signal.cause == FinishCause.StorageFull -> return Result.Over(StopReason.LowStorage)
                    else -> return null
                }
                is Signal.Failed, null -> return null
                Signal.Ready, Signal.Reopens -> Unit
            }
        }
    }

    /** One failure of the storage is not the end of the trip. */
    private suspend fun recordPatiently(): String = try {
        steps.record()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        delay(PAUSE)
        steps.record()
    }

    private suspend fun isReady(timeLeft: () -> Duration): Boolean {
        while (true) {
            when (next(timeLeft)) {
                Signal.Ready -> return true
                is Signal.Failed, null -> return false
                // Another way of opening it takes as long again.
                Signal.Reopens, is Signal.Pictures, is Signal.Ended -> Unit
            }
        }
    }

    /** Null if nothing comes in time. */
    private suspend fun next(timeLeft: () -> Duration): Signal? =
        withTimeoutOrNull(minOf(STEP_LIMIT, timeLeft())) { signals.receive() }
            .also { if (it is Signal.Failed) problem = it.problem }

    companion object {
        /** From the beginning until a recording runs again, or has ended for good. */
        val LIMIT = 20.seconds

        private val END_LIMIT = 5.seconds
        private val REAR_LIMIT = 12.seconds
        private val LAST_REAR_START = 8.seconds

        /** For opening the camera, and again for the first pictures. */
        private val STEP_LIMIT = 5.seconds
        private val PAUSE = 1.seconds
    }
}
