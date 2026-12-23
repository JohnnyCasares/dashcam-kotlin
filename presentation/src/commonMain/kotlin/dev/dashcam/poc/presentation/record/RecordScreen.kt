package dev.dashcam.poc.presentation.record

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.isBusy
import dev.dashcam.poc.presentation.CenteredMessage
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.MessageBar
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.PlatformViews
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatTimer
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

private val ControlStripSize = 168.dp
private val HintDuration = 4.seconds

@Composable
fun RecordScreen(
    viewModel: RecordViewModel,
    platformViews: PlatformViews,
    onOpenGallery: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LifecycleStartEffect(viewModel) {
        viewModel.onVisibleChanged(true)
        onStopOrDispose { viewModel.onVisibleChanged(false) }
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshPermissions()
        onPauseOrDispose {}
    }

    when (val current = state) {
        is RecordUiState.NeedsPermission -> PermissionContent(current.permanent, viewModel, onOpenGallery)
        is RecordUiState.Camera -> CameraContent(current, viewModel, platformViews, onOpenGallery)
    }
}

@Composable
private fun PermissionContent(
    permanent: Boolean,
    viewModel: RecordViewModel,
    onOpenGallery: () -> Unit,
) {
    ControlsLayout(
        content = {
            CenteredMessage(
                title = if (permanent) Strings.PERMISSION_DENIED_TITLE else Strings.PERMISSION_TITLE,
                text = Strings.PERMISSION_TEXT,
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
        galleryButton = { GalleryButton(enabled = true, onOpenGallery) },
    )
}

@Composable
private fun CameraContent(
    state: RecordUiState.Camera,
    viewModel: RecordViewModel,
    platformViews: PlatformViews,
    onOpenGallery: () -> Unit,
) {
    val phase = state.phase
    var showLeaveHint by remember(phase.isBusy) { mutableStateOf(false) }
    if (showLeaveHint) {
        LaunchedEffect(Unit) {
            delay(HintDuration)
            showLeaveHint = false
        }
    }
    platformViews.BackHandler(enabled = phase.isBusy) { showLeaveHint = true }

    Box(if (phase.isBusy) Modifier.fillMaxSize().keepScreenOn() else Modifier.fillMaxSize()) {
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
                    }
                    else -> Unit
                }
                StatusLabels(state, viewModel::enableSound, Modifier.align(Alignment.TopStart))
                val notice = state.notice
                val messageModifier = Modifier.align(Alignment.BottomCenter)
                if (showLeaveHint) {
                    MessageBar(Strings.STOP_BEFORE_LEAVING, { showLeaveHint = false }, messageModifier)
                } else if (notice != null) {
                    MessageBar(Strings.notice(notice), viewModel::dismissNotice, messageModifier)
                }
            },
            recordButton = {
                RecordButton(
                    isRecording = phase is Phase.Recording || phase is Phase.Stopping,
                    enabled = phase == Phase.Ready || phase is Phase.Recording,
                    onClick = viewModel::onRecordButton,
                )
            },
            galleryButton = {
                GalleryButton(
                    enabled = phase == Phase.Ready || phase == Phase.CameraOff || phase is Phase.Failed,
                    onClick = onOpenGallery,
                )
            },
        )
    }
}

/**
 * Places the controls in a strip at the bottom (portrait) or at the end edge (landscape), with the
 * record button always in the middle of that strip.
 */
@Composable
private fun ControlsLayout(
    content: @Composable BoxScope.() -> Unit,
    recordButton: @Composable () -> Unit,
    galleryButton: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight
        val safeArea = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        if (isLandscape) {
            Row(safeArea) {
                Box(Modifier.weight(1f).fillMaxHeight().padding(16.dp), content = content)
                Box(Modifier.width(ControlStripSize).fillMaxHeight()) {
                    Box(Modifier.align(Alignment.Center)) { recordButton() }
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)) { galleryButton() }
                }
            }
        } else {
            Column(safeArea) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), content = content)
                Box(Modifier.height(ControlStripSize).fillMaxWidth()) {
                    Box(Modifier.align(Alignment.Center)) { recordButton() }
                    Box(Modifier.align(Alignment.CenterStart).padding(start = 16.dp)) { galleryButton() }
                }
            }
        }
    }
}

@Composable
private fun StatusLabels(state: RecordUiState.Camera, onEnableSound: () -> Unit, modifier: Modifier) {
    val phase = state.phase
    val elapsedMs = when (phase) {
        is Phase.Recording -> phase.elapsedMs
        is Phase.Stopping -> phase.elapsedMs
        else -> null
    }
    val isSilent = if (phase is Phase.Recording) !phase.hasAudio else state.micMissing
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (elapsedMs != null) Timer(elapsedMs)
        if (phase is Phase.Stopping) Label(Strings.SAVING)
        if (isSilent && (phase == Phase.Ready || phase.isBusy)) {
            Label(
                Strings.NO_SOUND,
                color = DashCamColors.Warning,
                onClick = onEnableSound.takeIf { phase == Phase.Ready },
            )
        }
    }
}

@Composable
private fun Timer(elapsedMs: Long) {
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
            formatTimer(elapsedMs),
            color = DashCamColors.Text,
            style = TextStyle(fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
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

@Composable
private fun GalleryButton(enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = DashCamColors.Overlay,
            contentColor = DashCamColors.Text,
            disabledContainerColor = DashCamColors.Overlay,
            disabledContentColor = DashCamColors.Text,
        ),
        modifier = Modifier.height(56.dp).alpha(if (enabled) 1f else 0.38f),
    ) {
        Text(Strings.GALLERY, style = MaterialTheme.typography.titleMedium)
    }
}
