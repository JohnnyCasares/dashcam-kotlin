package dev.dashcam.poc.presentation.record

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PlatformViews
import dev.dashcam.poc.presentation.Strings
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private val DimText = Color(0xFF6A6A6A)
private val DimRecord = Color(0xFF7A2020)

/** A second tap of the same hand must not press what has just come back. */
private val AfterTouch = 500.milliseconds

/**
 * The dark page. The touch that ends it does nothing else: until the finger is gone and a moment longer, this stays
 * invisibly on top.
 */
@Composable
internal fun DarkCover(
    isDark: Boolean,
    takesBack: Boolean,
    time: String,
    minutes: Long,
    warning: String?,
    platformViews: PlatformViews,
    onWake: () -> Unit,
) {
    platformViews.BackHandler(enabled = isDark || takesBack, onBack = onWake)
    var isLeaving by remember { mutableStateOf(false) }
    var isTouched by remember { mutableStateOf(false) }
    LaunchedEffect(isDark, isTouched) {
        if (isDark) {
            isLeaving = true
        } else if (!isTouched) {
            delay(AfterTouch)
            isLeaving = false
        }
    }
    if (!isDark && !isLeaving) return
    if (isDark) platformViews.DarkWindow()
    val look = if (isDark) {
        Modifier.background(Color.Black).clearAndSetSemantics {
            role = Role.Button
            contentDescription = Strings.darkScreen(time, warning)
            onClick(label = Strings.LIGHT_UP) {
                onWake()
                true
            }
        }
    } else {
        Modifier
    }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(onWake) {
                awaitPointerEventScope {
                    while (true) {
                        val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                        changes.forEach { it.consume() }
                        isTouched = changes.any { it.pressed }
                        if (isTouched) onWake()
                    }
                }
            }
            .then(look),
    ) {
        if (isDark) DimStatus(time, minutes, warning)
    }
}

@Composable
private fun DimStatus(time: String, minutes: Long, warning: String?) {
    val (x, y) = dimPosition(minutes)
    Box(
        contentAlignment = BiasAlignment(x, y),
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.widthIn(max = 320.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(10.dp).background(DimRecord, CircleShape))
                Text(
                    time,
                    color = DimText,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = 28.sp),
                )
            }
            Text(Strings.TAP_TO_LIGHT_UP, color = DimText, style = MaterialTheme.typography.bodyMedium)
            if (warning != null) Text(warning, color = DimText, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * Where the text stands in this minute, from -1 to 1 in both directions, so that it does not burn into the display.
 * Multiples of these two numbers spread evenly and hardly ever come back to the same place.
 */
internal fun dimPosition(minutes: Long): Pair<Float, Float> {
    fun spread(step: Double) = ((minutes * step) % 1 * 2 - 1).toFloat()
    return spread(0.7549) to spread(0.5698)
}

/** A moon. */
@Composable
internal fun DarkButton(onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(DashCamColors.Overlay)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = Strings.DARK_SCREEN },
    ) {
        Canvas(Modifier.size(24.dp)) {
            val radius = size.width * 0.4f
            val disc = Path().apply { addOval(Rect(center, radius)) }
            val shadow = Path().apply { addOval(Rect(center + Offset(radius * 0.55f, -radius * 0.45f), radius * 0.85f)) }
            drawPath(Path.combine(PathOperation.Difference, disc, shadow), DashCamColors.Text)
        }
    }
}
