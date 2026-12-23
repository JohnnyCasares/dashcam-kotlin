package dev.dashcam.poc.presentation.record

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.Strings

/** A microphone; crossed out unless sound is recorded, on white when the user has turned it off. */
@Composable
internal fun SoundButton(isOn: Boolean, isAccessMissing: Boolean, onChange: (Boolean) -> Unit) {
    val color = when {
        !isOn -> DashCamColors.Background
        isAccessMissing -> DashCamColors.Warning
        else -> DashCamColors.Text
    }
    val background = if (isOn) DashCamColors.Overlay else DashCamColors.Text
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(background)
            .toggleable(value = isOn, role = Role.Switch, onValueChange = onChange)
            .semantics {
                contentDescription = Strings.RECORD_SOUND
                if (isOn && isAccessMissing) stateDescription = Strings.ON_WITHOUT_ACCESS
            },
    ) {
        Canvas(Modifier.size(24.dp)) {
            drawMicrophone(color)
            if (!isOn || isAccessMissing) drawCross(color, background)
        }
    }
}

/** Measured in twenty-fourths of the size. */
private fun DrawScope.at(x: Float, y: Float) = Offset(size.width * x / 24, size.height * y / 24)

private fun DrawScope.drawMicrophone(color: Color) {
    val unit = size.width / 24
    val stroke = Stroke(width = 2 * unit, cap = StrokeCap.Round)
    drawRoundRect(color, at(9f, 2f), Size(6 * unit, 12 * unit), CornerRadius(3 * unit))
    drawArc(color, 0f, 180f, useCenter = false, at(5.5f, 5f), Size(13 * unit, 13 * unit), style = stroke)
    drawLine(color, at(12f, 18f), at(12f, 21f), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawCross(color: Color, background: Color) {
    val unit = size.width / 24
    drawLine(background, at(5f, 2f), at(22f, 19f), 2.5f * unit)
    drawLine(color, at(3f, 3f), at(21f, 21f), 2 * unit, StrokeCap.Round)
}
