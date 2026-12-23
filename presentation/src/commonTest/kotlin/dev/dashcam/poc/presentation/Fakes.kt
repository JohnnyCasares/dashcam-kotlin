package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.PermissionGateway
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.RecordingDraft
import dev.dashcam.poc.domain.RecordingRepository
import dev.dashcam.poc.domain.VideoRecorder
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

/** A camera that works at once. */
class FakeVideoRecorder : VideoRecorder {
    private val channel = Channel<RecorderEvent>(Channel.UNLIMITED)
    override val events: Flow<RecorderEvent> = channel.receiveAsFlow()
    var isOpen = false
    var openCount = 0
    var openResult: RecorderEvent = RecorderEvent.CameraReady
    var recordingWithAudio: Boolean? = null
    private var draftId = ""

    override fun openCamera() {
        isOpen = true
        openCount++
        channel.trySend(openResult)
    }

    override fun closeCamera() {
        isOpen = false
    }

    override fun start(draft: RecordingDraft, withAudio: Boolean) {
        draftId = draft.id
        recordingWithAudio = withAudio
        channel.trySend(RecorderEvent.Started(draft.id, withAudio))
    }

    override fun stop() {
        channel.trySend(RecorderEvent.Finished(draftId, FinishCause.Requested))
    }
}

class FakeRecordingRepository : RecordingRepository {
    override val recordings = MutableStateFlow<List<Recording>?>(null)
    var stored = listOf<Recording>()
    var refreshError: Exception? = null
    var deleteSucceeds = true
    val deleted = mutableListOf<String>()

    override suspend fun refresh() {
        refreshError?.let { throw it }
        recordings.value = stored
    }

    override suspend fun delete(id: String): Boolean {
        deleted += id
        if (deleteSucceeds) {
            stored = stored.filter { it.id != id }
            recordings.value = stored
        }
        return deleteSucceeds
    }

    override suspend fun createDraft() = RecordingDraft("draft")
    override suspend fun commit(draft: RecordingDraft) = Recording(draft.id, 0, 1_000, 1_000)
    override suspend fun discard(draft: RecordingDraft) = Unit
    override suspend fun recoverInterrupted() = 0
    override suspend fun thumbnail(id: String) = id.encodeToByteArray()
    override suspend fun freeBytes() = Long.MAX_VALUE
}

class FakePermissionGateway(var state: PermissionState) : PermissionGateway {
    var answer = state
    var requestCount = 0
    var settingsOpened = 0

    override fun current() = state

    override suspend fun request(): PermissionState {
        requestCount++
        state = answer
        return state
    }

    override fun openAppSettings() {
        settingsOpened++
    }
}

fun permissions(
    camera: PermissionStatus = PermissionStatus.Granted,
    microphone: PermissionStatus = PermissionStatus.Granted,
) = PermissionState(camera, microphone)
