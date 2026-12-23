package dev.dashcam.poc.data

import kotlinx.coroutines.CancellationException

/**
 * Looks for something optional until it gets an answer, also if that is "nothing". A failure counts
 * as nothing for the moment, so it can never do harm.
 */
internal class CachedSearch<T : Any>(private val onFailure: (Exception) -> Unit) {
    private var isDone = false
    private var result: T? = null

    fun find(search: () -> T?): T? {
        if (isDone) return result
        try {
            result = search()
            isDone = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure(e)
        }
        return result
    }
}
