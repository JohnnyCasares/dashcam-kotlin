package dev.dashcam.poc.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import dev.dashcam.poc.domain.CameraCapabilities
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.RecordingDraft
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.VideoRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.TimeUnit

/** [scope] must run on the main thread and live as long as the process. */
class CameraXVideoRecorder(
    private val context: Context,
    private val files: RecordingFiles,
    private val scope: CoroutineScope,
) : VideoRecorder, CameraCapabilities {

    /** Belongs to this class instead of an Activity: the domain decides when the camera runs. */
    private class CameraLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }

    private class OpenCamera(
        val provider: ProcessCameraProvider,
        val preview: Preview,
        val videoCapture: VideoCapture<Recorder>,
        val state: LiveData<CameraState>,
        val stateObserver: Observer<CameraState>,
    )

    /** CameraX stops a recording whose object is garbage collected, so [recording] must be held. */
    private class ActiveRecording(val draftId: String, val recording: Recording)

    private val channel = Channel<RecorderEvent>(Channel.UNLIMITED)
    override val events: Flow<RecorderEvent> = channel.receiveAsFlow()

    private val _previewStream = MutableStateFlow<PreviewStream?>(null)

    /** Null while the camera is closed. */
    val previewStream: StateFlow<PreviewStream?> = _previewStream.asStateFlow()

    private val cameraLifecycle = CameraLifecycle()
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val _displayRotation = MutableStateFlow(readDisplayRotation())

    /** A `Surface.ROTATION_` value; up to date while the camera is open. */
    val displayRotation: StateFlow<Int> = _displayRotation.asStateFlow()

    private var camera: OpenCamera? = null

    /** Changes whenever the camera is opened or closed, which invalidates an unfinished open. */
    private var generation = 0

    private var activeRecording: ActiveRecording? = null

    /** Turning the phone by 180 degrees causes no configuration change, only a display change. */
    private val rotationListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            _displayRotation.value = readDisplayRotation()
            applyRotation()
        }
    }

    override fun openCamera(quality: VideoQuality) {
        closeCamera()
        val openGeneration = generation
        scope.launch {
            try {
                val provider = ProcessCameraProvider.awaitInstance(context)
                if (openGeneration == generation) bind(provider, quality)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open the camera", e)
                if (openGeneration == generation) emit(RecorderEvent.CameraFailed(CameraProblem.Unknown))
            }
        }
    }

    override fun closeCamera() {
        generation++
        activeRecording?.recording?.stop()
        val open = camera ?: return
        camera = null
        open.state.removeObserver(open.stateObserver)
        displayManager.unregisterDisplayListener(rotationListener)
        open.provider.unbind(open.preview, open.videoCapture)
        cameraLifecycle.moveTo(Lifecycle.State.CREATED)
        _previewStream.value = null
    }

    override fun start(draft: RecordingDraft, withAudio: Boolean) {
        val open = camera
        if (open == null) {
            emit(RecorderEvent.Finished(draft.id, FinishCause.SourceLost))
            return
        }
        try {
            val recording = startRecording(open.videoCapture.output, draft, withAudio)
            activeRecording = ActiveRecording(draft.id, recording)
        } catch (e: IOException) {
            reportStartFailure(draft, e)
        } catch (e: IllegalStateException) {
            reportStartFailure(draft, e)
        }
    }

    override fun stop() {
        activeRecording?.recording?.stop()
    }

    override suspend fun supportedQualities(): Set<VideoQuality> = try {
        val cameraInfo = ProcessCameraProvider.awaitInstance(context)
            .getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        val supported = Recorder.getVideoCapabilities(cameraInfo).getSupportedQualities(DynamicRange.SDR)
        VideoQuality.entries.filter { it.resolution in supported }.toSet()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Offering everything is harmless, because recording falls back to what the camera has.
        Log.w(TAG, "Cannot read the camera's video qualities", e)
        VideoQuality.entries.toSet()
    }

    private fun bind(provider: ProcessCameraProvider, quality: VideoQuality) {
        if (!provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
            emit(RecorderEvent.CameraFailed(CameraProblem.NoCamera))
            return
        }
        val rotation = readDisplayRotation()
        _displayRotation.value = rotation
        val sensorRotation = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA).sensorRotationDegrees
        val preview = Preview.Builder()
            // The same shape as the video, so the preview shows what is recorded.
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .build(),
            )
            .build()
        preview.setSurfaceProvider { request -> providePreview(request, sensorRotation) }
        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.fromOrderedList(
                    RESOLUTIONS.dropWhile { it != quality.resolution },
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                ),
            )
            .setTargetVideoEncodingBitRate(quality.videoBitsPerSecond)
            .build()
        val videoCapture = VideoCapture.Builder(recorder).setTargetRotation(rotation).build()

        val boundCamera = provider.bindToLifecycle(
            cameraLifecycle,
            CameraSelector.DEFAULT_BACK_CAMERA,
            preview,
            videoCapture,
        )
        val state = boundCamera.cameraInfo.cameraState
        val observer = CameraStateObserver()
        camera = OpenCamera(provider, preview, videoCapture, state, observer)
        displayManager.registerDisplayListener(rotationListener, Handler(Looper.getMainLooper()))
        cameraLifecycle.moveTo(Lifecycle.State.RESUMED)
        state.observe(cameraLifecycle, observer)
        observer.isInitialValue = false
    }

    private fun providePreview(request: SurfaceRequest, sensorRotation: Int) {
        val texture = PreviewTexture(request.resolution)
        val surface = Surface(texture)
        request.provideSurface(surface, context.mainExecutor) {
            // The camera has let go of the surface; releasing it any earlier would break the session.
            surface.release()
            texture.release()
        }
        _previewStream.value = PreviewStream(texture, request.resolution, sensorRotation)
    }

    /**
     * A recording keeps the orientation it started with. Other apps can turn the display while this
     * one is in the background, and that must not reach the running camera session.
     */
    private fun applyRotation() {
        if (activeRecording == null) camera?.videoCapture?.targetRotation = _displayRotation.value
    }

    private inner class CameraStateObserver : Observer<CameraState> {
        /** The value delivered while subscribing can still describe the previous opening. */
        var isInitialValue = true
        private var isReady = false

        override fun onChanged(value: CameraState) {
            val problem = value.error?.let { problemFor(it.code) }
            if (problem != null) {
                if (!isInitialValue) emit(RecorderEvent.CameraFailed(problem))
            } else if (value.type == CameraState.Type.OPEN && !isReady) {
                isReady = true
                emit(RecorderEvent.CameraReady)
            }
        }
    }

    private fun startRecording(recorder: Recorder, draft: RecordingDraft, withAudio: Boolean): Recording {
        val output = FileOutputOptions.Builder(files.pending(draft.id)).build()
        val pending = recorder.prepareRecording(context, output)
        val hasAudio = withAudio &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (hasAudio) pending.withAudioEnabled()

        var lastProgressMs = 0L
        return pending.start(context.mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> emit(RecorderEvent.Started(draft.id, hasAudio))
                is VideoRecordEvent.Status -> {
                    // CameraX reports every encoded frame, far more often than anyone needs.
                    val durationMs = TimeUnit.NANOSECONDS.toMillis(event.recordingStats.recordedDurationNanos)
                    if (durationMs - lastProgressMs >= PROGRESS_INTERVAL_MS) {
                        lastProgressMs = durationMs
                        emit(RecorderEvent.Progress(draft.id, durationMs))
                    }
                }
                is VideoRecordEvent.Finalize -> {
                    if (event.hasError()) Log.w(TAG, "Recording ended with error ${event.error}", event.cause)
                    if (activeRecording?.draftId == draft.id) activeRecording = null
                    applyRotation()
                    emit(RecorderEvent.Finished(draft.id, finishCauseFor(event.error)))
                }
            }
        }
    }

    private fun reportStartFailure(draft: RecordingDraft, cause: Exception) {
        Log.w(TAG, "Cannot start recording", cause)
        emit(RecorderEvent.Finished(draft.id, FinishCause.EncoderError))
    }

    private fun emit(event: RecorderEvent) {
        channel.trySend(event)
    }

    private fun readDisplayRotation(): Int = displayManager.getDisplay(Display.DEFAULT_DISPLAY).rotation

    private companion object {
        const val TAG = "DashCamCamera"
        const val PROGRESS_INTERVAL_MS = 200L

        /** From best to worst; a camera without the chosen one falls back downwards. */
        val RESOLUTIONS = listOf(Quality.FHD, Quality.HD, Quality.SD)

        val VideoQuality.resolution: Quality
            get() = when (this) {
                VideoQuality.High -> Quality.FHD
                VideoQuality.Standard -> Quality.HD
                VideoQuality.SpaceSaver -> Quality.SD
            }

        /** Null for errors CameraX recovers from; the session's timeouts cover failed recovery. */
        fun problemFor(errorCode: Int): CameraProblem? = when (errorCode) {
            CameraState.ERROR_OTHER_RECOVERABLE_ERROR -> null
            CameraState.ERROR_CAMERA_IN_USE,
            CameraState.ERROR_MAX_CAMERAS_IN_USE,
            -> CameraProblem.InUse
            CameraState.ERROR_CAMERA_DISABLED,
            CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED,
            -> CameraProblem.Disabled
            else -> CameraProblem.Unknown
        }

        fun finishCauseFor(error: Int): FinishCause = when (error) {
            VideoRecordEvent.Finalize.ERROR_NONE -> FinishCause.Requested
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> FinishCause.StorageFull
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> FinishCause.SourceLost
            VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> FinishCause.NoData
            else -> FinishCause.EncoderError
        }
    }
}
