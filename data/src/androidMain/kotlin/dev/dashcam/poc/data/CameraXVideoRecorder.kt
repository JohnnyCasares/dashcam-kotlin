package dev.dashcam.poc.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.camera.camera2.interop.cameraId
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
import dev.dashcam.poc.domain.LowPictureRate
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
    private val lowRateResults: LowRateResults,
    private val overrides: RecorderOverrides = RecorderOverrides(),
) : VideoRecorder, CameraCapabilities, CameraMonitor {

    /** Belongs to this class instead of an Activity: the domain decides when the camera runs. */
    private class CameraLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }

    /** What one opening asks for, so that the next one can do without if it fails. */
    private class Request(
        val config: CameraConfig,
        /** Null lets the camera decide. */
        val pictureRate: Range<Int>?,
        val lowRate: LowRateTrial,
        val usesWideLens: Boolean = false,
    ) {
        /** With a rate that the user has not chosen, the camera is not ready before it has delivered something. */
        var isWaitingForPicture = config.isRateAutomatic && pictureRate != null

        /** What the camera said while [isWaitingForPicture]. */
        var heldReady: RecorderEvent.CameraReady? = null

        /** Fewer pictures are chosen, but were not asked for because of an earlier failure. */
        val isInsteadOfLowRate
            get() = config.pictureRate == PictureRate.Low && pictureRate == null && lowRate.obstacle != null
    }

    /** One camera, or two that are drawn into the same picture. */
    private class OpenCamera(
        val request: Request,
        val control: CameraControl,
        val videoCapture: VideoCapture<Recorder>,
        /** Null for one camera. */
        val composition: Composition?,
        val states: List<ObservedState>,
    ) {
        /** Follows every change of the zoom. */
        var config: CameraConfig = request.config

        /** A recording got pictures from it. If it fails after that, it is not because of how it was opened. */
        var isProven = false
        var problem: CameraProblem? = null

        /** Another picture rate is wanted by now, but not before the recording has ended. */
        var isOutdated = false
    }

    /** The picture of two cameras. */
    private class Composition(
        /** The `Surface.ROTATION_` value it was laid out for. */
        val rotation: Int,
        private val preview: Preview,
        private val surfaceProvider: Preview.SurfaceProvider,
    ) {
        /**
         * CameraX draws the preview apart from the video, which goes on without it. With one camera this would
         * change what the camera itself delivers, so it is not done there.
         */
        var drawsPreview = true
            set(value) {
                if (field == value) return
                field = value
                preview.surfaceProvider = if (value) surfaceProvider else null
            }
    }

    private class ObservedState(val state: LiveData<CameraState>, val observer: CameraStateObserver)

    /** CameraX stops a recording whose object is garbage collected, so [recording] must be held. */
    private class ActiveRecording(val draftId: String, val camera: OpenCamera, private val recording: Recording) {
        private val startedMs = SystemClock.elapsedRealtime()
        val ageMs get() = SystemClock.elapsedRealtime() - startedMs
        var isStopped = false
            private set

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
    private val rotation = FrontRotation { displayManager.getDisplay(Display.DEFAULT_DISPLAY).rotation }

    /** A `Surface.ROTATION_` value; up to date while the app is in front. */
    val displayRotation: StateFlow<Int> = rotation.value

    /** Set before binding, because a bind that fails still has to be undone. */
    private var boundProvider: ProcessCameraProvider? = null

    /** Null until everything is bound. */
    private var camera: OpenCamera? = null

    /** Changes whenever the camera is opened or closed, which invalidates an unfinished open. */
    private var generation = 0

    private var activeRecording: ActiveRecording? = null

    /** Only for [RecorderOverrides]. */
    private var failedRearOpenings = 0

    private val unseenPreview = UnseenPreview(scope, ::hidePreview)

    /** Of the recording in progress; null does not split it. Read on the thread of CameraX's recorder. */
    @Volatile
    private var clipLength: Duration? = null

    /** Of the recording in progress, or else of the last one. Null before its first picture, and if it is not split. */
    @Volatile
    private var splittingMuxer: SplittingMuxer? = null

    /** Of the recording before. Read on the thread of CameraX's recorder. */
    @Volatile
    private var lastMeter: ClipMeter? = null

    private val lenses = CameraLenses(context)

    /** Until the next launch, the wide lens is then no longer offered. */
    private var isWideLensBroken = false

    /** What is known about fewer pictures with one camera, or with two together. */
    private class LowRate(val trial: LowRateTrial, val ranges: Map<VideoQuality, CachedSearch<Range<Int>>>)

    /** By the ids of the cameras. */
    private val lowRates = mutableMapOf<List<String>, LowRate>()

    /** Turning the phone by 180 degrees causes no configuration change, only a display change. */
    private val rotationListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            rotation.onDisplayChanged()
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
            wantedPicturesPerSecond = camera?.request?.pictureRate?.upper,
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

    /**
     * After an opening that failed: does without the lower rate, or else without the wide lens. So neither can be
     * the reason why there is no camera. False if [request] asked for nothing special. Not [isCertain] is what can
     * also happen to a camera that is only slow.
     */
    private fun openOtherwise(request: Request, isCertain: Boolean): Boolean {
        when {
            request.pictureRate != null -> {
                Log.w(TAG, "The camera does not work with fewer pictures, opening it as usual")
                request.lowRate.onOpeningFailed(isCertain)
            }
            request.usesWideLens -> {
                Log.w(TAG, "The wide lens does not work, using the main one")
                request.lowRate.onNormalFailed()
                isWideLensBroken = true
            }
            else -> {
                request.lowRate.onNormalFailed()
                return false
            }
        }
        openAgain(camera?.config ?: request.config)
        return true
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
        currentRecording()?.let { recording ->
            // It may never end, and the reason would be lost.
            if (hasNoPicturesAtLowRate(recording, endedByItself = false)) recording.camera.request.lowRate.onNoPictures()
        }
        activeRecording?.stop()
        val provider = boundProvider ?: return
        boundProvider = null
        camera?.states?.forEach { it.state.removeObserver(it.observer) }
        camera = null
        // Two cameras cannot be released in any other way, and nothing else uses the camera here.
        provider.unbindAll()
        cameraLifecycle.moveTo(Lifecycle.State.CREATED)
        _previewStream.value = null
    }

    /**
     * In front is less than visible: the app that comes next turns the display before this one is hidden, but after
     * it has been told that it is no longer in front.
     */
    fun setInFront(isInFront: Boolean) {
        displayManager.unregisterDisplayListener(rotationListener)
        if (isInFront) displayManager.registerDisplayListener(rotationListener, Handler(Looper.getMainLooper()))
        rotation.setInFront(isInFront)
        applyRotation()
    }

    fun setAppVisible(visible: Boolean) {
        unseenPreview.setAppVisible(visible)
        if (visible) camera?.composition?.drawsPreview = true
    }

    /** Saves the drawing, where that does not touch the recording. */
    private fun hidePreview() {
        val composition = camera?.composition
        if (composition == null || activeRecording == null || previewStream.value?.borrower != null) return
        composition.drawsPreview = false
        // Its texture is released as soon as nothing draws into it any more.
        _previewStream.value = null
    }

    override fun start(draft: RecordingDraft, withAudio: Boolean, isMuted: Boolean, clipLength: Duration?) {
        val open = camera
        if (open == null) {
            emit(RecorderEvent.Finished(draft.id, FinishCause.SourceLost))
            return
        }
        this.clipLength = overrides.clipLength ?: clipLength
        splittingMuxer?.meter?.let { lastMeter = it }
        splittingMuxer = null
        try {
            activeRecording = ActiveRecording(draft.id, open, startRecording(open, draft, withAudio, isMuted))
            unseenPreview.onRecordingStarted()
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

    /** The main one or the wide one, and the front one if the phone can use both. */
    private suspend fun camerasOf(mode: CameraMode, zoom: Zoom = Zoom.Ratio(1f)): List<CameraInfo> {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val pair = if (mode == CameraMode.FrontAndRear) lenses.frontAndRear(provider) else null
        if (pair != null) return listOf(pair.rear, pair.front)
        val mainLens = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        return listOf(wideLens(provider, mainLens)?.takeIf { zoom is Zoom.WideLens } ?: mainLens)
    }

    private fun wideLens(provider: ProcessCameraProvider, mainLens: CameraInfo): CameraInfo? =
        if (isWideLensBroken) null else lenses.wideLens(provider, mainLens)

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

    override suspend fun lowPictureRate(mode: CameraMode, zoom: Zoom): LowPictureRate? = try {
        val cameras = camerasOf(mode, zoom)
        val lowRate = lowRateFor(cameras)
        // The quality that asks most of the camera, so that a rate it has is there for the others too.
        val quality = qualitiesOf(cameras).firstOrNull()
        quality?.let { rangeOf(lowRate, cameras, it) }?.let { LowPictureRate(it.upper, lowRate.trial.obstacle) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Cannot ask for the camera", e)
        null
    }

    override fun retryLowPictureRate() {
        val open = camera
        val isReplaced = open?.request?.isInsteadOfLowRate == true
        lowRates.values.forEach { it.trial.tryAnew() }
        if (open == null || !isReplaced) return
        if (currentRecording() == null) openAgain(open.config) else open.isOutdated = true
    }

    private fun lowRateFor(cameras: List<CameraInfo>): LowRate {
        val ids = cameras.map { it.cameraId }
        return lowRates.getOrPut(ids) {
            LowRate(
                LowRateTrial(ids, lowRateResults),
                VideoQuality.entries.associateWith {
                    CachedSearch { e -> Log.w(TAG, "Cannot ask for the camera's picture rates", e) }
                },
            )
        }
    }

    /** Null if there is none. Never throws, because the camera can be opened without knowing. */
    private fun rangeOf(lowRate: LowRate, cameras: List<CameraInfo>, quality: VideoQuality): Range<Int>? =
        lowRate.ranges.getValue(quality).find {
            val rangesOfEach = cameras.map { camera ->
                // Only to ask with, because what is possible depends on what is wanted together.
                val session = SessionConfig(previewBuilder().build(), createVideoCapture(quality))
                camera.getSupportedFrameRateRanges(session).map { it.lower..it.upper }
            }
            commonLowRateOf(rangesOfEach)?.let { Range(it.first, it.last) }
        }

    private fun requestFor(
        config: CameraConfig,
        cameras: List<CameraInfo>,
        quality: VideoQuality = config.quality,
        usesWideLens: Boolean = false,
    ): Request {
        val lowRate = lowRateFor(cameras)
        val asksForLess = config.pictureRate == PictureRate.Low && lowRate.trial.isWanted
        val pictureRate = if (asksForLess) rangeOf(lowRate, cameras, quality) else null
        return Request(config, pictureRate, lowRate.trial, usesWideLens)
    }

    private fun bind(provider: ProcessCameraProvider, config: CameraConfig) {
        if (!provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
            emit(RecorderEvent.CameraFailed(CameraProblem.NoCamera))
            return
        }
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
        if (failedRearOpenings < overrides.failingRearOpenings) {
            failedRearOpenings++
            error("Requested by a test")
        }
        val mainLens = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        val wideLens = wideLens(provider, mainLens)
        val lens = wideLens?.takeIf { config.zoom is Zoom.WideLens } ?: mainLens
        val zoom = zoomCapabilities(mainLens, hasWideLens = wideLens != null)
        val sensorRotation = lens.sensorRotationDegrees
        val request = requestFor(config, listOf(lens), usesWideLens = lens !== mainLens)
        val preview = previewBuilder().build()
        preview.setSurfaceProvider { surface ->
            providePreview(surface, request) { PreviewStream(it, surface.resolution, sensorRotation) }
        }
        val videoCapture = createVideoCapture(config.quality, pictureRate = request.pictureRate)

        val boundCamera = try {
            provider.bindToLifecycle(cameraLifecycle, lens.cameraSelector, preview, videoCapture)
        } catch (e: Exception) {
            onBindFailure(e, request)
            return
        }
        val observer = CameraStateObserver(zoom) { onCameraEvent(it, request) }
        val states = listOf(ObservedState(boundCamera.cameraInfo.cameraState, observer))
        activate(OpenCamera(request, boundCamera.cameraControl, videoCapture, null, states), zoom)
    }

    /** CameraX draws both cameras into one picture: once for the video, and once more for the preview. */
    private fun bindBoth(
        provider: ProcessCameraProvider,
        config: CameraConfig,
        layout: DualLayout,
        pair: CameraLenses.Pair,
    ) {
        check(!overrides.failsWithBothAgain || failedRearOpenings == 0) { "Requested by a test" }
        val rotation = displayRotation.value
        val zoom = zoomCapabilities(pair.rear, hasWideLens = false)
        // CameraX would only ask what the rear camera can do.
        val cameras = listOf(pair.rear, pair.front)
        val recordedAs = config.quality.closestIn(qualitiesOf(cameras)) ?: config.quality
        val request = requestFor(config, cameras, recordedAs)
        // The layout is relative to the target rotation, so the preview needs it as well.
        val preview = previewBuilder().setTargetRotation(rotation).build()
        val surfaceProvider = Preview.SurfaceProvider { surface ->
            providePreview(surface, request) {
                PreviewStream(it, surface.resolution, sensorRotation = 0, rotation, showsWholePicture = true)
            }
        }
        preview.surfaceProvider = surfaceProvider
        val videoCapture = createVideoCapture(config.quality, recordedAs, request.pictureRate)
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
            onBindFailure(e, request)
            return
        }
        // CameraX reuses what it created for an earlier binding of this pair, with the old layout.
        bound.setCompositionSettings(compositions)
        // Both cameras act as one here, whose zoom is that of the rear camera.
        val boundCamera = bound.cameras.first()
        val events = DualCameraEvents { onCameraEvent(it, request) }
        val states = listOf(
            ObservedState(pair.rear.cameraState, CameraStateObserver(zoom, events::onRear)),
            ObservedState(pair.front.cameraState, CameraStateObserver(zoom, events::onFront)),
        )
        val composition = Composition(rotation, preview, surfaceProvider)
        activate(OpenCamera(request, boundCamera.cameraControl, videoCapture, composition, states), zoom)
    }

    private fun onBindFailure(e: Exception, request: Request) {
        if (!openOtherwise(request, isCertain = true)) throw e
        Log.w(TAG, "That was the reason", e)
    }

    private fun activate(open: OpenCamera, zoom: ZoomCapabilities) {
        // Before the camera starts, so that the first visible frame has the right zoom.
        (open.config.zoom as? Zoom.Ratio)?.let { open.control.applyZoom(zoom.clamp(it.value)) }
        camera = open
        cameraLifecycle.moveTo(Lifecycle.State.RESUMED)
        open.states.forEach {
            it.state.observe(cameraLifecycle, it.observer)
            it.observer.isSubscribing = false
        }
        if (open.request.pictureRate != null || open.request.usesWideLens) replaceUnlessReady(open.request)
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
        val builder = VideoCapture.Builder(recorder).setTargetRotation(displayRotation.value)
        pictureRate?.let(builder::setTargetFrameRate)
        return builder.build()
    }

    private fun createSplittingMuxer(clipLength: Duration) =
        SplittingMuxer(clipLength, files, overrides.failingSwitch, ::emit, lastMeter, _finishedClips::tryEmit)
            .also { splittingMuxer = it }

    private fun onCameraEvent(event: RecorderEvent, request: Request) {
        if (event is RecorderEvent.CameraFailed) camera?.problem = event.problem
        when {
            event is RecorderEvent.CameraReady && request.isWaitingForPicture -> request.heldReady = event
            event is RecorderEvent.CameraReady -> {
                if (request.pictureRate == null) request.lowRate.onNormalOpened() else request.lowRate.onLowOpened()
                emit(
                    event.copy(
                        picturesPerSecond = request.pictureRate?.upper,
                        usesBothCameras = camera?.composition != null,
                    ),
                )
            }
            !isOpeningFault(event) -> emit(event)
            request.pictureRate != null && camera?.isProven != true -> when (currentRecording()) {
                // A camera can say that it is open and fail right after.
                null -> openOtherwise(request, isCertain = !isReady())
                // This recording is lost, and its end decides how to go on.
                else -> emit(event)
            }
            request.usesWideLens && !isReady() -> openOtherwise(request, isCertain = true)
            else -> {
                request.lowRate.onNormalFailed()
                // Otherwise a saved choice of the wide lens would fail again on every retry.
                if (request.usesWideLens) isWideLensBroken = true
                emit(event)
            }
        }
    }

    /** A camera that another app uses or that the user has turned off has nothing to do with how it is opened. */
    private fun isOpeningFault(event: RecorderEvent) = event is RecorderEvent.CameraFailed && isUnexplained(event.problem)

    private fun isUnexplained(problem: CameraProblem) =
        problem == CameraProblem.Unknown || problem == CameraProblem.FrontCamera

    /**
     * Whether fewer pictures were asked for and none came, for no other known reason. A recording that was stopped
     * must have had the time for one. A good camera needs a fraction of a second.
     */
    private fun hasNoPicturesAtLowRate(recording: ActiveRecording, endedByItself: Boolean): Boolean {
        val open = recording.camera
        if (open.request.pictureRate == null || open.isProven) return false
        return when (val problem = open.problem) {
            null -> endedByItself || recording.ageMs >= PATIENCE_MS
            else -> isUnexplained(problem)
        }
    }

    /** Leaves the next attempt enough of the time the session allows for opening. */
    private fun replaceUnlessReady(request: Request) {
        val openGeneration = generation
        scope.launch {
            delay(ATTEMPT_TIMEOUT)
            if (openGeneration == generation && !isReady()) openOtherwise(request, isCertain = false)
        }
    }

    /** One that was made with an earlier opening can still be ending, or never end. */
    private fun currentRecording(): ActiveRecording? = activeRecording?.takeIf { it.camera === camera }

    /** Whether everything that was opened really runs. */
    private fun isReady(): Boolean =
        camera?.let { open -> !open.request.isWaitingForPicture && open.states.all { it.observer.isReady } } == true

    private fun onFirstPreviewPicture(request: Request) {
        if (overrides.hidesLowRatePreview) return
        request.isWaitingForPicture = false
        // Otherwise the camera has yet to say so, or another one is open by now.
        val ready = request.heldReady ?: return
        if (camera?.request === request) onCameraEvent(ready, request)
    }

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

    private fun providePreview(
        surfaceRequest: SurfaceRequest,
        request: Request,
        createStream: (SurfaceTexture) -> PreviewStream,
    ) {
        val texture = PreviewTexture(
            surfaceRequest.resolution,
            onFirstPicture = if (request.isWaitingForPicture) ({ onFirstPreviewPicture(request) }) else null,
        )
        val surface = Surface(texture)
        surfaceRequest.provideSurface(surface, context.mainExecutor) {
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
        if (currentRecording() != null) return
        if (open.composition == null) {
            open.videoCapture.targetRotation = displayRotation.value
        } else if (open.composition.rotation != displayRotation.value) {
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
            if (openGeneration != generation || isReady()) return@launch
            camera?.request?.lowRate?.onNormalFailed()
            emit(RecorderEvent.CameraFailed(CameraProblem.Timeout))
        }
    }

    private fun startRecording(
        open: OpenCamera,
        draft: RecordingDraft,
        withAudio: Boolean,
        isMuted: Boolean,
    ): Recording {
        val output = FileOutputOptions.Builder(files.pending(draft.id)).build()
        val pending = open.videoCapture.output.prepareRecording(context, output)
        val canRecordAudio = withAudio &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (canRecordAudio) pending.withAudioEnabled(isMuted)

        var lastProgressMs = 0L
        val sound = SoundReports()
        return pending.start(context.mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start ->
                    emit(RecorderEvent.Started(draft.id, sound.next(event.recordingStats.audioStats.audioState)))
                is VideoRecordEvent.Status -> {
                    // CameraX reports every encoded frame, far more often than anyone needs.
                    val durationMs = TimeUnit.NANOSECONDS.toMillis(event.recordingStats.recordedDurationNanos)
                    if (durationMs - lastProgressMs >= PROGRESS_INTERVAL_MS && !hidesProgress(open)) {
                        lastProgressMs = durationMs
                        if (!open.isProven) onFirstPictures(open)
                        val state = event.recordingStats.audioStats.audioState
                        emit(RecorderEvent.Progress(draft.id, durationMs, sound.next(state)))
                    }
                }
                is VideoRecordEvent.Finalize -> {
                    if (event.hasError()) Log.w(TAG, "Recording ended with error ${event.error}", event.cause)
                    emit(RecorderEvent.Finished(draft.id, onFinalized(draft, finishCauseFor(event.error))))
                }
            }
        }
    }

    private fun onFirstPictures(open: OpenCamera) {
        open.isProven = true
        if (open.request.pictureRate != null) open.request.lowRate.onPictures()
    }

    /** Why it has really ended. */
    private fun onFinalized(draft: RecordingDraft, cause: FinishCause): FinishCause {
        val recording = activeRecording?.takeIf { it.draftId == draft.id } ?: return cause
        activeRecording = null
        val open = recording.camera
        val endedByItself = !recording.isStopped && cause != FinishCause.StorageFull
        if (!hasNoPicturesAtLowRate(recording, endedByItself)) {
            if (open.isOutdated && camera === open) openAgain(open.config) else applyRotation()
            return cause
        }
        Log.w(TAG, "No pictures came when fewer were asked for, opening the camera as usual")
        open.request.lowRate.onNoPictures()
        if (camera !== open) return cause
        openAgain(open.config)
        return FinishCause.NothingAtLowRate
    }

    private fun hidesProgress(open: OpenCamera) = overrides.hidesLowRatePictures && open.request.pictureRate != null

    private fun reportStartFailure(draft: RecordingDraft, cause: Exception) {
        Log.w(TAG, "Cannot start recording", cause)
        emit(RecorderEvent.Finished(draft.id, FinishCause.EncoderError))
    }

    private fun emit(event: RecorderEvent) {
        channel.trySend(event)
    }

    private fun Size.toPictureSize() = PictureSize(width, height)

    private companion object {
        const val TAG = "DashCamCamera"
        const val PROGRESS_INTERVAL_MS = 200L
        val ATTEMPT_TIMEOUT = 4.seconds
        val CAMERA_SERVICE_LOSS = 1.seconds
        val REBIND_TIMEOUT = 10.seconds

        /** Less than the session waits for the first picture. */
        const val PATIENCE_MS = 4_000L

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
