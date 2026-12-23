package dev.dashcam.poc.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow

class FakeVideoRecorder : VideoRecorder {
    private val channel = Channel<RecorderEvent>(Channel.UNLIMITED)
    override val events: Flow<RecorderEvent> = channel.receiveAsFlow()

    var openCount = 0
    var closeCount = 0
    var stopCount = 0
    val started = mutableListOf<Pair<String, Boolean>>()

    fun emit(event: RecorderEvent) {
        channel.trySend(event).getOrThrow()
    }

    override fun openCamera() {
        openCount++
    }

    override fun closeCamera() {
        closeCount++
    }

    override fun start(draft: RecordingDraft, withAudio: Boolean) {
        started += draft.id to withAudio
    }

    override fun stop() {
        stopCount++
    }
}

class FakeRecordingRepository : RecordingRepository {
    override val recordings: StateFlow<List<Recording>?> = MutableStateFlow(null)

    var free = Long.MAX_VALUE
    var freeError: Exception? = null
    var draftError: Exception? = null
    var commitError: Exception? = null
    var commitKeepsFile = true

    /** When set, the call suspends until the test completes it. */
    var freeGate: CompletableDeferred<Unit>? = null
    var draftGate: CompletableDeferred<Unit>? = null
    var commitGate: CompletableDeferred<Unit>? = null

    var draftCount = 0
    var freeCheckCount = 0
    val committed = mutableListOf<String>()
    val discarded = mutableListOf<String>()

    override suspend fun freeBytes(): Long {
        freeCheckCount++
        freeGate?.await()
        freeError?.let { throw it }
        return free
    }

    override suspend fun createDraft(): RecordingDraft {
        draftGate?.await()
        draftError?.let { throw it }
        return RecordingDraft("draft${++draftCount}")
    }

    override suspend fun commit(draft: RecordingDraft): Recording? {
        committed += draft.id
        commitGate?.await()
        commitError?.let { throw it }
        return if (commitKeepsFile) Recording(draft.id, 0, 1_000, 1_000) else null
    }

    override suspend fun discard(draft: RecordingDraft) {
        discarded += draft.id
    }

    override suspend fun refresh() = Unit
    override suspend fun recoverInterrupted() = 0
    override suspend fun delete(id: String) = true
    override suspend fun thumbnail(id: String): ByteArray? = null
}
