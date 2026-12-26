package dev.dashcam.poc.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Asks a part of Android that can hang, which nothing can end. After [patience] nobody waits for the answer any
 * longer, and nobody asks again before the call has returned. [calls] needs threads that nothing else waits for.
 */
internal class PatientCaller(private val calls: CoroutineScope, private val patience: Duration = 10.seconds) {
    @Volatile
    private var hanging: Job? = null

    /** Null if there is no answer in time. */
    suspend fun <T : Any> ask(call: () -> T): T? {
        if (hanging?.isCompleted == false) return null
        // Not a child of the one who asks, who could otherwise not go on either.
        val answer = calls.async { call() }
        var isAnswered = false
        try {
            return withTimeoutOrNull(patience) { answer.await() }.also { isAnswered = it != null }
        } finally {
            if (!isAnswered) {
                answer.cancel()
                hanging = answer
            }
        }
    }
}
