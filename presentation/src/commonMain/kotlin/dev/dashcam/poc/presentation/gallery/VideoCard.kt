package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatDuration
import dev.dashcam.poc.presentation.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val VIDEO_ASPECT_RATIO = 16f / 9f

/** A trip or a clip: picture, title, length and size. */
@Composable
internal fun VideoCard(
    picture: Recording,
    title: String,
    durationMs: Long?,
    sizeBytes: Long,
    loadThumbnail: suspend (String) -> ByteArray?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    isOpenable: Boolean = durationMs != null,
    pictureWidth: Dp = 128.dp,
    details: @Composable () -> Unit = {},
    /** Below everything else, over the whole width. */
    footer: @Composable () -> Unit = {},
    buttons: @Composable () -> Unit,
) = Column(
    modifier
        .fillMaxWidth()
        .clip(PanelShape)
        .background(DashCamColors.Surface)
        .clickable(enabled = isOpenable, onClick = onOpen)
        .padding(8.dp),
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Thumbnail(picture, pictureWidth, loadThumbnail)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, color = DashCamColors.Text, style = MaterialTheme.typography.titleSmall)
            Text(
                "${durationMs?.let(::formatDuration) ?: Strings.DAMAGED} | ${formatSize(sizeBytes)}",
                color = DashCamColors.SecondaryText,
                style = MaterialTheme.typography.bodyMedium,
            )
            details()
        }
        buttons()
    }
    footer()
}

/** Filled while the clip is protected from automatic deletion. */
@Composable
internal fun KeepButton(isKept: Boolean, onChange: (Boolean) -> Unit, description: String = "") {
    val label = if (isKept) Strings.KEPT else Strings.KEEP
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .toggleable(value = isKept, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = "$label $description".trim() },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .background(if (isKept) DashCamColors.Accent else Color.Transparent, CircleShape),
        ) {
            LockIcon(isKept, if (isKept) DashCamColors.OnAccent else DashCamColors.SecondaryText)
        }
    }
}

/** Open unless [isClosed]. */
@Composable
internal fun LockIcon(isClosed: Boolean, color: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        val line = this.size.width / 12
        fun at(x: Float, y: Float) = Offset(this.size.width * x, this.size.height * y)
        val body = Size(this.size.width * 0.64f, this.size.height * 0.44f)
        drawRect(color, at(0.18f, 0.46f), body, style = if (isClosed) Fill else Stroke(line))
        drawArc(
            color,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = at(0.31f, 0.1f),
            size = Size(this.size.width * 0.38f, this.size.height * 0.38f),
            style = Stroke(line),
        )
        drawLine(color, at(0.31f, 0.29f), at(0.31f, 0.46f), line)
        if (isClosed) drawLine(color, at(0.69f, 0.29f), at(0.69f, 0.46f), line)
    }
}

@Composable
internal fun BinButton(description: String, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp).semantics { contentDescription = description }) { BinIcon() }
}

@Composable
private fun Thumbnail(recording: Recording, width: Dp, load: suspend (String) -> ByteArray?) {
    val image by produceState<ImageBitmap?>(null, recording.id) {
        if (recording.durationMs != null) value = load(recording.id)?.let { decode(it) }
    }
    Box(
        Modifier
            .width(width)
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
