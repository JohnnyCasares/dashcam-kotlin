package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.presentation.CenteredMessage
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.MessageBar
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.PlatformViews
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.TopBar
import dev.dashcam.poc.presentation.formatDate
import dev.dashcam.poc.presentation.formatDuration
import dev.dashcam.poc.presentation.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val VIDEO_ASPECT_RATIO = 16f / 9f

@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel,
    platformViews: PlatformViews,
    recordingBar: @Composable () -> Unit,
    onOpenVideo: (String) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.refresh() }
    platformViews.BackHandler(enabled = true, onBack)

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column {
            TopBar(title = Strings.VIDEOS, onBack = onBack) {
                val count = state.recordings?.size
                if (count != null) {
                    Text(
                        "$count",
                        color = DashCamColors.SecondaryText,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                }
            }
            recordingBar()
            val recordings = state.recordings
            when {
                state.storageUnavailable ->
                    CenteredMessage(title = null, text = Strings.STORAGE_UNAVAILABLE) {
                        PrimaryButton(Strings.TRY_AGAIN, viewModel::refresh)
                    }
                recordings == null -> CenteredMessage(title = null, text = Strings.LOADING)
                recordings.isEmpty() ->
                    CenteredMessage(Strings.EMPTY_TITLE, Strings.EMPTY_TEXT) {
                        PrimaryButton(Strings.RECORD, onBack)
                    }
                else -> RecordingGrid(recordings, viewModel, onOpenVideo)
            }
        }
        if (state.deleteFailed) {
            MessageBar(
                Strings.DELETE_FAILED,
                onClick = viewModel::dismissDeleteError,
                background = DashCamColors.Warning,
                color = DashCamColors.Background,
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
            )
        } else if (state.lastVideoMissing) {
            MessageBar(
                Strings.VIDEO_MISSING,
                onClick = viewModel::refresh,
                background = DashCamColors.Warning,
                color = DashCamColors.Background,
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
            )
        }
    }
    state.awaitingDeleteConfirmation?.let { recording ->
        DeleteDialog(recording, viewModel::confirmDelete, viewModel::cancelDelete)
    }
}

@Composable
private fun RecordingGrid(
    recordings: List<Recording>,
    viewModel: GalleryViewModel,
    onOpenVideo: (String) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(300.dp),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(recordings, key = { it.id }) { recording ->
            RecordingCard(
                recording = recording,
                loadThumbnail = viewModel::thumbnail,
                onOpen = { onOpenVideo(recording.id) },
                onDelete = { viewModel.askToDelete(recording) },
            )
        }
    }
}

@Composable
private fun RecordingCard(
    recording: Recording,
    loadThumbnail: suspend (String) -> ByteArray?,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val date = formatDate(recording.createdAtEpochMs)
    val duration = recording.durationMs?.let(::formatDuration)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .clickable(enabled = duration != null, onClick = onOpen)
            .padding(8.dp),
    ) {
        Thumbnail(recording, loadThumbnail)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(date, color = DashCamColors.Text, style = MaterialTheme.typography.titleSmall)
            Text(
                "${duration ?: Strings.DAMAGED} | ${formatSize(recording.sizeBytes)}",
                color = DashCamColors.SecondaryText,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(48.dp).semantics { contentDescription = Strings.deleteVideo(date) },
        ) {
            BinIcon()
        }
    }
}

@Composable
private fun Thumbnail(recording: Recording, load: suspend (String) -> ByteArray?) {
    val image by produceState<ImageBitmap?>(null, recording.id) {
        if (recording.durationMs != null) value = load(recording.id)?.let { decode(it) }
    }
    Box(
        Modifier
            .width(128.dp)
            .aspectRatio(VIDEO_ASPECT_RATIO)
            .clip(RoundedCornerShape(8.dp))
            .background(DashCamColors.SecondaryText.copy(alpha = 0.3f)),
    ) {
        image?.let {
            Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

private suspend fun decode(jpeg: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
    runCatching { jpeg.decodeToImageBitmap() }.getOrNull()
}

@Composable
private fun BinIcon() {
    Canvas(Modifier.size(24.dp)) {
        val color = DashCamColors.SecondaryText
        val line = 2.dp.toPx()
        fun at(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        drawLine(color, at(0.12f, 0.25f), at(0.88f, 0.25f), line, StrokeCap.Round)
        drawLine(color, at(0.38f, 0.12f), at(0.62f, 0.12f), line, StrokeCap.Round)
        drawRect(color, at(0.24f, 0.25f), Size(size.width * 0.52f, size.height * 0.64f), style = Stroke(line))
        drawLine(color, at(0.42f, 0.42f), at(0.42f, 0.72f), line, StrokeCap.Round)
        drawLine(color, at(0.58f, 0.42f), at(0.58f, 0.72f), line, StrokeCap.Round)
    }
}

@Composable
private fun DeleteDialog(recording: Recording, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val details = Strings.deleteDetails(
        date = formatDate(recording.createdAtEpochMs),
        duration = recording.durationMs?.let(::formatDuration),
    )
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(Strings.DELETE_TITLE) },
        text = { Text(details) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DashCamColors.Record,
                    contentColor = DashCamColors.Text,
                ),
            ) { Text(Strings.DELETE) }
        },
        dismissButton = { TextButton(onCancel) { Text(Strings.CANCEL) } },
    )
}
