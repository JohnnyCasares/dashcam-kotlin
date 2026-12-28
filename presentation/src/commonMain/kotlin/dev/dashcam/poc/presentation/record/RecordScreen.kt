package dev.dashcam.poc.presentation.record

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.MomentState
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.Restart
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.domain.TripLogState
import dev.dashcam.poc.domain.isBusy
import dev.dashcam.poc.presentation.CenteredMessage
import dev.dashcam.poc.presentation.ConfirmDialog
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.MessageBar
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.PlatformViews
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatTimer
import dev.dashcam.poc.presentation.soundColor

private val ControlStripSize = 168.dp
private val RecordButtonSpace = 112.dp
private val StripButtonHeight = 56.dp
private val SmallestButtonText = 12.dp

/** The sound button and the space below it. */
private val TopButtonSpace = 68.dp

@Composable
fun RecordScreen(
    viewModel: RecordViewModel,
    platformViews: PlatformViews,
    permissionNote: String,
    question: @Composable () -> Unit,
    isSliding: () -> Boolean,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LifecycleResumeEffect(viewModel) {
        viewModel.refreshPermissions()
        onPauseOrDispose {}
    }

    when (val current = state) {
        is RecordUiState.NeedsPermission ->
            PermissionContent(current.permanent, permissionNote, viewModel, onOpenGallery, onOpenSettings)
        is RecordUiState.Camera ->
            CameraContent(current, viewModel, platformViews, question, isSliding, onOpenGallery, onOpenSettings)
    }
}

@Composable
private fun PermissionContent(
    permanent: Boolean,
    permissionNote: String,
    viewModel: RecordViewModel,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    ControlsLayout(
        content = {
            CenteredMessage(
                title = if (permanent) Strings.PERMISSION_DENIED_TITLE else Strings.PERMISSION_TITLE,
                text = "${Strings.PERMISSION_TEXT} $permissionNote",
            ) {
                if (permanent) {
                    PrimaryButton(Strings.OPEN_SETTINGS, viewModel::openSettings)
                    TextButton(viewModel::requestPermissions, Modifier.heightIn(min = 48.dp)) {
                        Text(Strings.TRY_AGAIN)
                    }
                } else {
                    PrimaryButton(Strings.ALLOW_ACCESS, viewModel::requestPermissions)
                }
            }
        },
        recordButton = {},
        galleryButton = { StripButton(Strings.GALLERY, onOpenGallery) },
        settingsButton = { StripButton(Strings.SETTINGS, onOpenSettings) },
    )
}

@Composable
private fun CameraContent(
    state: RecordUiState.Camera,
    viewModel: RecordViewModel,
    platformViews: PlatformViews,
    question: @Composable () -> Unit,
    isSliding: () -> Boolean,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val phase = state.phase
    val isDark by viewModel.isDark.collectAsStateWithLifecycle()
    val takesBack by viewModel.darkScreenTakesBack.collectAsStateWithLifecycle()
    val screen = Modifier
        .fillMaxSize()
        .onTouch(viewModel::onTouch)
        .pinchToZoom(isSliding, viewModel::onPinch, viewModel::onPinchEnd)
    Box(if (phase.isBusy) screen.keepScreenOn() else screen) {
        // Nothing is drawn below the dark page. The camera goes on, as it does behind another app.
        if (!isDark) LitContent(state, viewModel, platformViews, question, onOpenGallery, onOpenSettings)
        DarkCover(
            isDark = isDark,
            takesBack = takesBack,
            time = formatTimer(state.tripMs),
            minutes = state.tripMs / 60_000,
            warning = Strings.heat(state.heat, state.coolRate).takeIf { state.heat == CoolLevel.VeryHot },
            platformViews = platformViews,
            onWake = viewModel::lightUp,
        )
    }
}

/** Tells about every touch without taking part in it. */
private fun Modifier.onTouch(onTouch: (isDown: Boolean) -> Unit) = pointerInput(onTouch) {
    awaitPointerEventScope {
        while (true) onTouch(awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed })
    }
}

@Composable
private fun LitContent(
    state: RecordUiState.Camera,
    viewModel: RecordViewModel,
    platformViews: PlatformViews,
    question: @Composable () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val phase = state.phase
    val moment by viewModel.moment.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        // Needed while opening too: the camera is ready only once it can draw into the preview.
        platformViews.CameraPreview(Modifier.fillMaxSize())
        if (phase != Phase.Ready && !phase.isBusy) {
            Box(Modifier.fillMaxSize().background(DashCamColors.Background))
        }
        ControlsLayout(
            content = {
                when (phase) {
                    Phase.CameraOff, Phase.Opening -> CenteredMessage(title = null, text = Strings.STARTING_CAMERA)
                    is Phase.Failed -> CenteredMessage(Strings.cameraProblem(phase.problem), text = null) {
                        PrimaryButton(Strings.TRY_AGAIN, viewModel::retryCamera)
                        if (state.canUseRearOnly) {
                            TextButton(viewModel::useRearOnly, Modifier.heightIn(min = 48.dp)) {
                                Text(Strings.USE_REAR_ONLY)
                            }
                        }
                    }
                    else -> Unit
                }
            },
            status = { StatusLabels(state, onAllowSound = { viewModel.setSound(true) }) },
            soundButton = {
                if (phase == Phase.Ready || phase.isBusy) {
                    SoundButton(state.wantsSound, !state.isMicrophoneAllowed, viewModel::setSound)
                }
            },
            darkButton = { if (phase is Phase.Recording) DarkButton(viewModel::goDark) },
            message = {
                val result = moment.result
                val notice = state.notice
                val hint = state.hint
                // The answer to the button beside it goes by itself, except for a problem.
                val showsResult = result != null &&
                    (result != MomentState.Incomplete || notice == null && hint == null)
                // Always there, because a screen reader only reads out what changes inside.
                Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    if (showsResult) {
                        val isProblem = result == MomentState.Incomplete
                        Label(Strings.moment(result), if (isProblem) DashCamColors.Warning else DashCamColors.Text)
                    }
                }
                when {
                    showsResult -> Unit
                    notice != null -> MessageBar(Strings.notice(notice), viewModel::dismissNotice)
                    hint != null -> MessageBar(Strings.hint(hint), viewModel::dismissHint)
                    moment.tellsAboutOneFile -> MessageBar(Strings.ONE_FILE_NEWS, viewModel::dismissOneFileNews)
                    !phase.isBusy -> question()
                }
            },
            hasMomentButton = state.canStop,
            momentButton = { modifier ->
                if (state.canStop) StripButton(Strings.SAVE_MOMENT, viewModel::saveMoment, modifier)
            },
            zoomControl = { isVertical ->
                state.zoom?.let { ZoomControl(it, phase.isBusy, isVertical, viewModel::selectZoom) }
            },
            recordButton = {
                RecordButton(
                    isRecording = state.canStop || phase is Phase.Stopping,
                    enabled = state.canStop || phase == Phase.Ready || phase == Phase.Opening,
                    onClick = viewModel::onRecordButton,
                )
            },
            galleryButton = { StripButton(Strings.GALLERY, onOpenGallery) },
            settingsButton = { StripButton(Strings.SETTINGS, onOpenSettings) },
        )
    }
    if (moment.asksAboutOneFile) {
        ConfirmDialog(
            title = Strings.ONE_FILE_TITLE,
            text = Strings.ONE_FILE_TEXT,
            confirm = Strings.KEEP,
            isDestructive = false,
            onConfirm = viewModel::keepOneFile,
            cancel = Strings.DO_NOT_KEEP,
            onCancel = viewModel::takeBackOneFile,
            onDismiss = viewModel::closeOneFileQuestion,
        )
    }
}

/**
 * Places the controls in a strip at the bottom (portrait) or at the end edge (landscape), with the
 * record button always in the middle of that strip. The zoom control lies on the content, beside the
 * strip and centred on the record button; a message never covers it, nor the sound button above it. The dark button is
 * where there is more room, below the sound button (portrait) or beside it (landscape). The moment button is in the lower
 * start corner of the content, away from the record button, which would stop the recording. With large letters a message
 * can need more room than there is, and then it can be scrolled.
 */
@Composable
private fun ControlsLayout(
    content: @Composable BoxScope.() -> Unit,
    recordButton: @Composable () -> Unit,
    galleryButton: @Composable () -> Unit,
    settingsButton: @Composable () -> Unit,
    status: @Composable () -> Unit = {},
    soundButton: @Composable () -> Unit = {},
    darkButton: @Composable () -> Unit = {},
    message: @Composable () -> Unit = {},
    hasMomentButton: Boolean = false,
    momentButton: @Composable (Modifier) -> Unit = {},
    zoomControl: @Composable (isVertical: Boolean) -> Unit = {},
) {
    val topRow = @Composable { isLandscape: Boolean ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            // What does not fit above the message or the moment button can be scrolled.
            Box(Modifier.weight(1f).scrollableIfNeeded()) { status() }
            if (isLandscape) {
                darkButton()
                soundButton()
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    soundButton()
                    darkButton()
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight
        val safeArea = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        if (isLandscape) {
            Row(safeArea) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    Box(Modifier.fillMaxSize().padding(16.dp), content = content)
                    // Without vertical padding, because every button of the column needs the height.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.BottomCenter,
                            modifier = Modifier.weight(1f).fillMaxHeight().padding(vertical = 16.dp),
                        ) {
                            Box(Modifier.align(Alignment.TopStart).padding(bottom = StripButtonHeight + 12.dp)) {
                                topRow(true)
                            }
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth().padding(top = TopButtonSpace),
                            ) {
                                momentButton(Modifier)
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.weight(1f).scrollableIfNeeded(),
                                ) { message() }
                            }
                        }
                        zoomControl(true)
                    }
                }
                Box(Modifier.width(ControlStripSize).fillMaxHeight()) {
                    Box(Modifier.align(Alignment.TopCenter).padding(top = 16.dp)) { settingsButton() }
                    Box(Modifier.align(Alignment.Center)) { recordButton() }
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)) { galleryButton() }
                }
            }
        } else {
            // The button to save a moment and the status above need room too.
            val messageHeight = if (hasMomentButton) maxHeight / 4 else maxHeight / 3
            Column(safeArea) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                    content()
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(Modifier.weight(1f)) { topRow(false) }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.heightIn(max = messageHeight).scrollableIfNeeded(),
                        ) { message() }
                        momentButton(Modifier.align(Alignment.Start))
                        zoomControl(false)
                    }
                }
                // Equal shares beside the record button, so large text can never push into it.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.height(ControlStripSize).fillMaxWidth().padding(horizontal = 12.dp),
                ) {
                    Box(Modifier.weight(1f)) { galleryButton() }
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.width(RecordButtonSpace)) {
                        recordButton()
                    }
                    Box(contentAlignment = Alignment.CenterEnd, modifier = Modifier.weight(1f)) { settingsButton() }
                }
            }
        }
    }
}

/** Leaves the touches to others as long as everything fits. */
@Composable
private fun Modifier.scrollableIfNeeded(): Modifier {
    val scroll = rememberScrollState()
    return verticalScroll(scroll, enabled = scroll.maxValue > 0)
}

@Composable
private fun StatusLabels(state: RecordUiState.Camera, onAllowSound: () -> Unit) {
    val phase = state.phase
    val hasTimer = phase is Phase.Recording || phase is Phase.Stopping || state.restart == Restart.VeryHot
    // Turned off before a recording, the crossed-out microphone says enough.
    val sound = state.sound.takeIf { phase.isBusy || it == Sound.Unavailable }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasTimer) Timer(state.tripMs)
        when {
            phase is Phase.Stopping -> Label(Strings.SAVING)
            state.restart != null -> Label(Strings.startingAgain(state.restart))
            // Otherwise it takes no time worth telling.
            state.isWaitingForCamera -> Label(Strings.STARTING_WITH_CAMERA)
        }
        sound?.let { Strings.soundProblem(it) }?.let { problem ->
            Label(problem, soundColor(sound), onClick = onAllowSound.takeIf { phase == Phase.Ready })
        }
        if (phase is Phase.Recording && !phase.continuesInBackground) {
            Label(Strings.KEEP_APP_OPEN, color = DashCamColors.Warning)
        }
        Strings.tripLogState(state.tripLog)?.let { tripLog ->
            val isGoingWell = state.tripLog == TripLogState.Logging || state.tripLog == TripLogState.Searching
            Sign(tripLog, if (isGoingWell) DashCamColors.Text else DashCamColors.Warning)
        }
        // The message says the same, and needs the room.
        if (state.isFrontCameraOff && state.notice !is Notice.FrontCameraOff) Sign(Strings.FRONT_CAMERA_OFF, DashCamColors.Warning)
        Strings.heat(state.heat, state.coolRate)?.let { Sign(it, DashCamColors.Warning) }
    }
}

/** Small, because it is only there to know. */
@Composable
private fun Sign(text: String, color: Color) {
    Text(
        text,
        color = color,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .clip(PanelShape)
            .background(DashCamColors.Overlay)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun Timer(tripMs: Long) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .clip(PanelShape)
            .background(DashCamColors.Overlay)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Box(Modifier.size(16.dp).background(DashCamColors.Record, CircleShape))
        Text(
            formatTimer(tripMs),
            color = DashCamColors.Text,
            style = TextStyle(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            maxLines = 1,
            // Shrinks beside the sound button when the user has chosen very large text.
            autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = 40.sp),
        )
    }
}

@Composable
private fun Label(
    text: String,
    color: Color = DashCamColors.Text,
    onClick: (() -> Unit)? = null,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(PanelShape)
            .background(DashCamColors.Overlay)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(text, color = color, style = MaterialTheme.typography.titleMedium)
    }
}

/** The text shrinks to fit when the user has chosen very large text. */
@Composable
private fun StripButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.titleMedium
    val smallest = with(LocalDensity.current) { SmallestButtonText.toSp() }
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = DashCamColors.Overlay,
            contentColor = DashCamColors.Text,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = modifier.height(StripButtonHeight),
    ) {
        Text(
            text,
            style = style,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = smallest, maxFontSize = style.fontSize),
        )
    }
}
