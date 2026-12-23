package dev.dashcam.poc.presentation.record

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dashcam.poc.domain.Zoom
import dev.dashcam.poc.domain.ZoomState
import dev.dashcam.poc.presentation.DashCamColors

private val ButtonSize = 56.dp
private val ButtonSpacing = 8.dp
private val SmallestLabel = 12.dp

/** A row or a column with as many buttons as fit. */
@Composable
fun ZoomControl(state: ZoomState, isBusy: Boolean, isVertical: Boolean, onSelect: (Zoom) -> Unit) {
    BoxWithConstraints(contentAlignment = Alignment.Center) {
        val length = if (isVertical) maxHeight else maxWidth
        val maxCount = ((length + ButtonSpacing) / (ButtonSize + ButtonSpacing)).toInt()
        val arrangement = Arrangement.spacedBy(ButtonSpacing)
        val content = @Composable {
            zoomButtons(state, isBusy, maxCount).forEach { button ->
                ZoomButtonView(button, onClick = { onSelect(button.zoom) })
            }
        }
        if (isVertical) Column(verticalArrangement = arrangement) { content() }
        else Row(horizontalArrangement = arrangement) { content() }
    }
}

/** A disabled button still takes the tap, because the user is then told why. */
@Composable
private fun ZoomButtonView(button: ZoomButton, onClick: () -> Unit) {
    val smallest = with(LocalDensity.current) { SmallestLabel.toSp() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(ButtonSize)
            .alpha(if (button.isEnabled) 1f else 0.5f)
            .clip(CircleShape)
            .background(if (button.isSelected) DashCamColors.Accent else DashCamColors.Overlay)
            .selectable(selected = button.isSelected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = button.description }
            .padding(horizontal = 4.dp),
    ) {
        Text(
            button.label,
            color = if (button.isSelected) DashCamColors.OnAccent else DashCamColors.Text,
            style = TextStyle(fontWeight = FontWeight.Bold),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = smallest, maxFontSize = 18.sp),
        )
    }
}

/** [onPinch] gets the change since its last call as a factor; [onEnd] follows every touch. */
fun Modifier.pinchToZoom(onPinch: (Float) -> Unit, onEnd: () -> Unit): Modifier =
    pointerInput(onPinch) {
        detectTransformGestures { _, _, factor, _ -> if (factor != 1f) onPinch(factor) }
    }.pointerInput(onEnd) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val event = awaitPointerEvent()
            } while (event.changes.any { it.pressed })
            onEnd()
        }
    }
