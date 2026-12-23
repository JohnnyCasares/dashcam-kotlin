package dev.dashcam.poc.presentation.record

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.Strings

/** A red disc to start, a red square to stop; the size never changes. */
@Composable
fun RecordButton(
    isRecording: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = if (isRecording) Strings.STOP_RECORDING else Strings.START_RECORDING
    Canvas(
        modifier
            .size(104.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        val ring = 4.dp.toPx()
        drawCircle(DashCamColors.Overlay)
        drawCircle(Color.White, radius = (size.minDimension - ring) / 2, style = Stroke(ring))
        if (isRecording) {
            val side = 44.dp.toPx()
            drawRoundRect(
                DashCamColors.Record,
                topLeft = Offset(center.x - side / 2, center.y - side / 2),
                size = Size(side, side),
                cornerRadius = CornerRadius(8.dp.toPx()),
            )
        } else {
            drawCircle(DashCamColors.Record, radius = size.minDimension / 2 - ring * 2)
        }
    }
}
