package dev.dashcam.poc.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ConcurrentCamera.SingleCameraConfig
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCaseGroup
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
import androidx.camera.video.internal.muxer.Media3MuxerImpl
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LiveData
import dev.dashcam.poc.domain.CameraCapabilities
import dev.dashcam.poc.domain.CameraConfig
import dev.dashcam.poc.domain.CameraFigures
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.CameraMonitor
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.ClipFigures
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.FinishCause
import dev.dashcam.poc.domain.PictureRate
import dev.dashcam.poc.domain.PictureSize
import dev.dashcam.poc.domain.PreviewUse
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.RecordingDraft
import dev.dashcam.poc.domain.StreamSizes
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.VideoRecorder
import dev.dashcam.poc.domain.Zoom
import dev.dashcam.poc.domain.ZoomCapabilities
import dev.dashcam.poc.domain.closestIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** [scope] must run on the main thread and live as long as the process. */
class CameraXVideoRecorder(
    private val context: Context,
    private val files: RecordingFiles,
    private val scope: CoroutineScope,
    private val overrides: SplitOverrides = SplitOverrides(),
) : VideoRecorder, CameraCapabilities, CameraMonitor {

    /** Belongs to this class instead of an Activity: the domain decides when the camera runs. */
    private class CameraLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }

    /** One camera, or two that are drawn into the same picture. */
    private class OpenCamera(
        /** Follows every change of the zoom. */
        var config: CameraConfig,
        val control: CameraControl,
        val videoCapture: VideoCapture<Recorder>,
        /** The `Surface.ROTATION_` value a composed picture was laid out for; null for one camera. */
        val composedRotation: Int?,
        val states: List<ObservedState>,
        /** What was asked for; null lets the camera decide. */
        val pictureRate: Range<Int>? = null,
    ) {
        /** A recording got pictures from it. If it fails after that, it is not because of how it was opened. */
        var isProven = false
    }

    private class ObservedState(val state: LiveData<CameraState>, val observer: CameraStateObserver)

    /** CameraX stops a recording whose object is garbage collected, so [recording] must be held. */
    private class ActiveRecording(val draftId: String, private val recording: Recording) {
        private var isStopped = false

        fun stop() {
            isStopped = true
            recording.stop()
        }

        /** CameraX throws once the recording has been stopped. */
        fun setMuted(muted: Boolean) {
            if (!isStopped) recording.mute(muted)
        }
    }

    private val channel = Channel<RecorderEvent>(Channel.UNLIMITED)
    override val events: Flow<RecorderEvent> = channel.receiveAsFlow()

    /** Never holds the recording up: what nobody has taken in time is dropped. */
    private val _finishedClips = MutableSharedFlow<ClipFigures>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val finishedClips: Flow<ClipFigures> = _finishedClips.asSharedFlow()

    private val _previewStream = MutableStateFlow<PreviewStream?>(null)

    /** Null while the camera is closed. */
    val previewStream: StateFlow<PreviewStream?> = _previewStream.asStateFlow()

    private val cameraLifecycle = CameraLifecycle()
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val _displayRotation = MutableStateFlow(readDisplayRotation())

    /** A `Surface.ROTATION_` value; up to date while the camera is open. */
    val displayRotation: StateFlow<Int> = _displayRotation.asStateFlow()

    /** Set before binding, because a bind that fails still has to be undone. */
    private var boundProvider: ProcessCameraProvider? = null

    /** Null until everything is bound. */
    private var camera: OpenCamera? = null

    /** Changes whenever the camera is opened or closed, which invalidates an unfinished open. */
    private var generation = 0

    private var activeRecording: ActiveRecording? = null

    /** Of the recording in progress; null does not split it. Read on the thread of CameraX's recorder. */
    @Volatile
    private var clipLength: Duration? = null

    /** Of the recording in progress, or else of the last one. Null before its first picture, and if it is not split. */
    @Volatile
    private var splittingMuxer: SplittingMuxer? = null

    private val lenses = CameraLenses(context)

    /** Until the next launch, the wide lens is then no longer offered. */
    private var isWideLensBroken = false

    /**
     * Until the next launch, the camera is then opened without asking for less work. So whatever keeps the phone
     * cool can never be the reason why there is no camera.
     */
    private var isSavingBroken = false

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

    override val sizes: StreamSizes
        get() = StreamSizes(
            video = camera?.videoCapture?.resolutionInfo?.resolution?.toPictureSize(),
            preview = previewStream.value?.bufferSize?.toPictureSize(),
        )

    override fun read(): CameraFigures {
        val stream = previewStream.value
        return CameraFigures(
            preview = when {
                stream == null -> PreviewUse.Off
                stream.borrower == null -> PreviewUse.Hidden
                else -> PreviewUse.Drawn
            },
            pictures = if (clipLength == null) null else splittingMuxer?.pictures ?: 0,
            wantedPicturesPerSecond = camera?.pictureRate?.upper,
        )
    }

    override fun openCamera(config: CameraConfig) {
        closeCamera()
        val openGeneration = generation
        scope.launch {
            try {
                val provider = ProcessCameraProvider.awaitInstance(context)
                if (openGeneration != generation) return@launch
                bind(provider, config)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open the camera", e)
                if (openGeneration != generation) return@launch
                emit(RecorderEvent.CameraFailed(CameraProblem.Unknown))
            }
        }
    }

    private fun replaceWideLens(config: CameraConfig) {
        Log.w(TAG, "The wide lens does not work, using the main one")
        isWideLensBroken = true
        openAgain(config)
    }

    private fun openWithoutSaving(config: CameraConfig) {
        Log.w(TAG, "The camera does not work when asked for less, opening it as usual")
        isSavingBroken = true
        openAgain(camera?.config ?: config)
    }

    private fun openAgain(config: CameraConfig) {
        closeCamera()
        emit(RecorderEvent.CameraReopens)
        val closedGeneration = generation
        scope.launch {
            // A bad lens can take the phone's camera service down for a few seconds. CameraX waits for
            // it, but gives up on a camera that was opened before it noticed.
            delay(CAMERA_SERVICE_LOSS)
            if (closedGeneration != generation) return@launch
            openCamera(config)
            failUnlessReady()
        }
    }

    override fun setZoomRatio(ratio: Float) {
        val open = camera ?: return
        open.config = open.config.copy(zoom = Zoom.Ratio(ratio))
        open.control.applyZoom(ratio)
    }

    override fun closeCamera() {
        generation++
        activeRecording?.stop()
        val provider = boundProvider ?: return
        boundProvider = null
        camera?.states?.forEach { it.state.removeObserver(it.observer) }
        camera = null
        displayManager.unregisterDisplayListener(rotationListener)
        // Two cameras cannot be released in any other way, and nothing else uses the camera here.
        provider.unbindAll()
        cameraLifecycle.moveTo(Lifecycle.State.CREATED)
        _previewStream.value = null
    }

    override fun start(draft: RecordingDraft, withAudio: Boolean, clipLength: Duration?) {
        val open = camera
        if (open == null) {
            emit(RecorderEvent.Finished(draft.id, FinishCause.SourceLost))
            return
        }
        this.clipLength = overrides.clipLength ?: clipLength
        splittingMuxer = null
        try {
            val recording = startRecording(open.videoCapture.output, draft, withAudio)
            activeRecording = ActiveRecording(draft.id, recording)
        } catch (e: IOException) {
            reportStartFailure(draft, e)
        } catch (e: IllegalStateException) {
            reportStartFailure(draft, e)
        }
    }

    override fun setMuted(muted: Boolean) {
        activeRecording?.setMuted(muted)
    }

    override fun stop() {
        activeRecording?.stop()
    }

    override suspend fun supportedQualities(mode: CameraMode): Set<VideoQuality> = try {
        qualitiesOf(camerasOf(mode))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Offering everything is harmless, because recording falls back to what the camera has.
        Log.w(TAG, "Cannot read the camera's video qualities", e)
        VideoQuality.entries.toSet()
    }

    /** The main one, and the front one if the phone can use both. */
    private suspend fun camerasOf(mode: CameraMode): List<CameraInfo> {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val pair = if (mode == CameraMode.FrontAndRear) lenses.frontAndRear(provider) else null
        return pair?.let { listOf(it.rear, it.front) }
            ?: listOf(provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA))
    }

    /** Those that every one of [cameras] can record. */
    private fun qualitiesOf(cameras: List<CameraInfo>): Set<VideoQuality> {
        val supported = cameras
            .map { Recorder.getVideoCapabilities(it).getSupportedQualities(DynamicRange.SDR).toSet() }
            .reduce(Set<Quality>::intersect)
        return VideoQuality.entries.filter { it.resolution in supported }.toSet()
    }

    override suspend fun supportsFrontAndRear(): Boolean = try {
        lenses.frontAndRear(ProcessCameraProvider.awaitInstance(context)) != null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Cannot ask for both cameras", e)
        false
    }

    override suspend fun lowPictureRate(mode: CameraMode): Int? = try {
        val cameras = camerasOf(mode)
        // The quality that asks most of the camera, so that a rate it has is there for the others too.
        val quality = qualitiesOf(cameras).firstOrNull()
        if (isSavingBroken || quality == null) null else lowRateRange(cameras, quality)?.upper
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Cannot ask for the camera", e)
        null
    }

    /** What to ask [cameras] for with [config]; null lets them decide. */
    private fun pictureRateFor(config: CameraConfig, cameras: List<CameraInfo>, quality: VideoQuality): Range<Int>? =
        if (config.pictureRate == PictureRate.Normal || isSavingBroken) null else lowRateRange(cameras, quality)

    /** Null if there is none. Never throws, because the camera can be opened without knowing. */
    private fun lowRateRange(cameras: List<CameraInfo>, quality: VideoQuality): Range<Int>? = try {
        val rangesOfEach = cameras.map { camera ->
            // Only to ask with, because what is possible depends on what is wanted together.
            val session = SessionConfig(previewBuilder().build(), createVideoCapture(quality))
            camera.getSupportedFrameRateRanges(session).map { it.lower..it.upper }
        }
        commonLowRateOf(rangesOfEach)?.let { Range(it.first, it.last) }
    } catch (e: Exception) {
        Log.w(TAG, "Cannot ask for the camera's picture rates", e)
        null
    }

    private fun bind(provider: ProcessCameraProvider, config: CameraConfig) {
        if (!provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
            emit(RecorderEvent.CameraFailed(CameraProblem.NoCamera))
            return
        }
        _displayRotation.value = readDisplayRotation()
        boundProvider = provider
        val layout = config.dualLayout
        val pair = if (layout == null) null else lenses.frontAndRear(provider)
        if (layout == null || pair == null) {
            bindOne(provider, config)
        } else {
            bindBoth(provider, config, layout, pair)
        }
    }

    private fun bindOne(provider: ProcessCameraProvider, config: CameraConfig) {
        val mainLens = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        val wideLens = if (isWideLensBroken) null else lenses.wideLens(provider, mainLens)
        val lens = wideLens?.takeIf { config.zoom is Zoom.WideLens } ?: mainLens
        val usesWideLens = lens !== mainLens
        val zoom = zoomCapabilities(mainLens, hasWideLens = wideLens != null)
        val sensorRotation = lens.sensorRotationDegrees
        val preview = previewBuilder().build()
        preview.setSurfaceProvider { request ->
            providePreview(request) { PreviewStream(it, request.resolution, sensorRotation) }
        }
        val pictureRate = pictureRateFor(config, listOf(lens), config.quality)
        val videoCapture = createVideoCapture(config.quality, pictureRate = pictureRate)
        val asksForLess = pictureRate != null

        val boundCamera = try {
            provider.bindToLifecycle(cameraLifecycle, lens.cameraSelector, preview, videoCapture)
        } catch (e: Exception) {
            if (!asksForLess && !usesWideLens) throw e
            Log.w(TAG, "Cannot open the ${if (usesWideLens) "wide" else "main"} lens", e)
            if (asksForLess) openWithoutSaving(config) else replaceWideLens(config)
            return
        }
        val observer = CameraStateObserver(zoom) { event ->
            when {
                asksForLess && isSavingFault(event) -> onSavingFault(event, config)
                usesWideLens -> onWideLensEvent(event, config)
                else -> emit(event)
            }
        }
        val states = listOf(ObservedState(boundCamera.cameraInfo.cameraState, observer))
        activate(OpenCamera(config, boundCamera.cameraControl, videoCapture, null, states, pictureRate), zoom)
        when {
            asksForLess -> unlessReady { openWithoutSaving(config) }
            usesWideLens -> unlessReady { replaceWideLens(config) }
        }
    }

    /** CameraX draws both cameras into one picture, which the preview and the video share. */
    private fun bindBoth(
        provider: ProcessCameraProvider,
        config: CameraConfig,
        layout: DualLayout,
        pair: CameraLenses.Pair,
    ) {
        val rotation = _displayRotation.value
        val zoom = zoomCapabilities(pair.rear, hasWideLens = false)
        // The layout is relative to the target rotation, so the preview needs it as well.
        val preview = previewBuilder().setTargetRotation(rotation).build()
        preview.setSurfaceProvider { request ->
            providePreview(request) {
                PreviewStream(it, request.resolution, sensorRotation = 0, rotation, showsWholePicture = true)
            }
        }
        // CameraX would only ask what the rear camera can do.
        val cameras = listOf(pair.rear, pair.front)
        val recordedAs = config.quality.closestIn(qualitiesOf(cameras)) ?: config.quality
        val pictureRate = pictureRateFor(config, cameras, recordedAs)
        val videoCapture = createVideoCapture(config.quality, recordedAs, pictureRate)
        val asksForLess = pictureRate != null
        val useCases = UseCaseGroup.Builder().addUseCase(preview).addUseCase(videoCapture).build()
        val placement = placementFor(layout, isPortrait = pair.rear.getSensorRotationDegrees(rotation) % 180 != 0)

        val compositions = listOf(
            placement.rear.toCompositionSettings(zOrder = 0),
            placement.front.toCompositionSettings(zOrder = 1),
        )
        val bound = try {
            provider.bindToLifecycle(
                cameras.zip(compositions) { lens, composition ->
                    SingleCameraConfig(lens.cameraSelector, useCases, composition, cameraLifecycle)
                },
            )
        } catch (e: Exception) {
            if (!asksForLess) throw e
            Log.w(TAG, "Cannot open both cameras", e)
            openWithoutSaving(config)
            return
        }
        // CameraX reuses what it created for an earlier binding of this pair, with the old layout.
        bound.setCompositionSettings(compositions)
        // Both cameras act as one here, whose zoom is that of the rear camera.
        val boundCamera = bound.cameras.first()
        val events = DualCameraEvents { event ->
            if (asksForLess && isSavingFault(event)) onSavingFault(event, config) else emit(event)
        }
        val states = listOf(
            ObservedState(pair.rear.cameraState, CameraStateObserver(zoom, events::onRear)),
            ObservedState(pair.front.cameraState, CameraStateObserver(zoom, events::onFront)),
        )
        activate(OpenCamera(config, boundCamera.cameraControl, videoCapture, rotation, states, pictureRate), zoom)
        if (asksForLess) unlessReady { openWithoutSaving(config) }
    }

    private fun activate(open: OpenCamera, zoom: ZoomCapabilities) {
        // Before the camera starts, so that the first visible frame has the right zoom.
        (open.config.zoom as? Zoom.Ratio)?.let { open.control.applyZoom(zoom.clamp(it.value)) }
        camera = open
        displayManager.registerDisplayListener(rotationListener, Handler(Looper.getMainLooper()))
        cameraLifecycle.moveTo(Lifecycle.State.RESUMED)
        open.states.forEach {
            it.state.observe(cameraLifecycle, it.observer)
            it.observer.isSubscribing = false
        }
    }

    private fun previewBuilder() = Preview.Builder()
        // The same shape as the video, so the preview shows what is recorded.
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .build(),
        )

    @SuppressLint("RestrictedApi") // See SplittingMuxer.
    private fun createVideoCapture(
        quality: VideoQuality,
        recordedAs: VideoQuality = quality,
        pictureRate: Range<Int>? = null,
    ): VideoCapture<Recorder> {
        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.fromOrderedList(
                    RESOLUTIONS.dropWhile { it != recordedAs.resolution },
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                ),
            )
            .setTargetVideoEncodingBitRate(quality.videoBitsPerSecond)
            .setMuxerFactory { clipLength?.let(::createSplittingMuxer) ?: Media3MuxerImpl() }
            .build()
        val builder = VideoCapture.Builder(recorder).setTargetRotation(_displayRotation.value)
        pictureRate?.let(builder::setTargetFrameRate)
        return builder.build()
    }

    private fun createSplittingMuxer(clipLength: Duration) =
        SplittingMuxer(clipLength, files, overrides.failingSwitch, ::emit, _finishedClips::tryEmit)
            .also { splittingMuxer = it }

    /**
     * A lens that fails after it was ready is retired too. Otherwise a saved choice of the wide lens
     * would fail again on every retry.
     */
    private fun onWideLensEvent(event: RecorderEvent, config: CameraConfig) {
        when {
            !isOpeningFault(event) -> emit(event)
            !isReady() -> replaceWideLens(config)
            else -> {
                isWideLensBroken = true
                emit(event)
            }
        }
    }

    /** A camera that another app uses or that the user has turned off has nothing to do with how it is opened. */
    private fun isOpeningFault(event: RecorderEvent) = event is RecorderEvent.CameraFailed &&
        (event.problem == CameraProblem.Unknown || event.problem == CameraProblem.FrontCamera)

    private fun isSavingFault(event: RecorderEvent) = isOpeningFault(event) && camera?.isProven != true

    /** A camera can say that it is open and fail right after, when the session has already accepted it. */
    private fun onSavingFault(event: RecorderEvent, config: CameraConfig) {
        if (activeRecording == null) {
            openWithoutSaving(config)
        } else {
            // This recording is lost, because it needs the camera that has just failed.
            isSavingBroken = true
            emit(event)
        }
    }

    /** Leaves the next attempt enough of the time the session allows for opening. */
    private fun unlessReady(replace: () -> Unit) {
        val openGeneration = generation
        scope.launch {
            delay(ATTEMPT_TIMEOUT)
            if (openGeneration == generation && !isReady()) replace()
        }
    }

    /** Whether everything that was opened really runs. */
    private fun isReady(): Boolean = camera?.states?.all { it.observer.isReady } == true

    private fun zoomCapabilities(mainLens: CameraInfo, hasWideLens: Boolean): ZoomCapabilities {
        val state = mainLens.zoomState.value
        return ZoomCapabilities(state?.minZoomRatio ?: 1f, state?.maxZoomRatio ?: 1f, hasWideLens)
    }

    private fun CameraControl.applyZoom(ratio: Float) {
        val result = setZoomRatio(ratio)
        result.addListener(
            {
                try {
                    result.get()
                } catch (e: ExecutionException) {
                    // Cancelled is normal: a newer value replaced this one, or the camera starts later.
                    if (e.cause !is CameraControl.OperationCanceledException) Log.w(TAG, "Cannot zoom to $ratio", e)
                }
            },
            context.mainExecutor,
        )
    }

    private fun providePreview(request: SurfaceRequest, createStream: (SurfaceTexture) -> PreviewStream) {
        val texture = PreviewTexture(request.resolution)
        val surface = Surface(texture)
        request.provideSurface(surface, context.mainExecutor) {
            // The camera has let go of the surface; releasing it any earlier would break the session.
            surface.release()
            texture.release()
        }
        _previewStream.value = createStream(texture)
    }

    /**
     * A recording keeps the orientation it started with. Other apps can turn the display while this
     * one is in the background, and that must not reach the running camera session.
     */
    private fun applyRotation() {
        val open = camera ?: return
        if (activeRecording != null) return
        if (open.composedRotation == null) {
            open.videoCapture.targetRotation = _displayRotation.value
        } else if (open.composedRotation != _displayRotation.value) {
            composeAgain(open)
        }
    }

    /**
     * A composed picture is laid out for one rotation. The session ignores the second "ready", and a
     * recording started meanwhile begins with the first new frame.
     */
    private fun composeAgain(open: OpenCamera) {
        val provider = boundProvider ?: return
        closeCamera()
        try {
            bind(provider, open.config)
            failUnlessReady()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot turn the picture", e)
            emit(RecorderEvent.CameraFailed(CameraProblem.Unknown))
        }
    }

    /** The session does not know about this opening, so its own timeout does not cover it. */
    private fun failUnlessReady() {
        val openGeneration = generation
        scope.launch {
            delay(REBIND_TIMEOUT)
            if (openGeneration == generation && !isReady()) emit(RecorderEvent.CameraFailed(CameraProblem.Timeout))
        }
    }

    private fun startRecording(recorder: Recorder, draft: RecordingDraft, withAudio: Boolean): Recording {
        val output = FileOutputOptions.Builder(files.pending(draft.id)).build()
        val pending = recorder.prepareRecording(context, output)
        val canRecordAudio = withAudio &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (canRecordAudio) pending.withAudioEnabled()

        var lastProgressMs = 0L
        val sound = SoundReports()
        return pending.start(context.mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start ->
                    emit(RecorderEvent.Started(draft.id, sound.next(event.recordingStats.audioStats.audioState)))
                is VideoRecordEvent.Status -> {
                    // CameraX reports every encoded frame, far more often than anyone needs.
                    val durationMs = TimeUnit.NANOSECONDS.toMillis(event.recordingStats.recordedDurationNanos)
                    if (durationMs - lastProgressMs >= PROGRESS_INTERVAL_MS) {
                        lastProgressMs = durationMs
                        camera?.isProven = true
                        val state = event.recordingStats.audioStats.audioState
                        emit(RecorderEvent.Progress(draft.id, durationMs, sound.next(state)))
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

    private fun Size.toPictureSize() = PictureSize(width, height)

    private fun readDisplayRotation(): Int = displayManager.getDisplay(Display.DEFAULT_DISPLAY).rotation

    private companion object {
        const val TAG = "DashCamCamera"
        const val PROGRESS_INTERVAL_MS = 200L
        val ATTEMPT_TIMEOUT = 4.seconds
        val CAMERA_SERVICE_LOSS = 1.seconds
        val REBIND_TIMEOUT = 10.seconds

        /** From best to worst; a camera without the chosen one falls back downwards. */
        val RESOLUTIONS = listOf(Quality.FHD, Quality.HD, Quality.SD)

        val VideoQuality.resolution: Quality
            get() = when (this) {
                VideoQuality.High -> Quality.FHD
                VideoQuality.Standard -> Quality.HD
                VideoQuality.SpaceSaver -> Quality.SD
            }
    }
}
