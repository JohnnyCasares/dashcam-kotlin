package dev.dashcam.poc.presentation

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.domain.Sound

object DashCamColors {
    val Background = Color(0xFF0E1113)
    val Surface = Color(0xFF1A1F23)
    val Record = Color(0xFFE5383B)
    val Text = Color(0xFFF2F4F5)
    val SecondaryText = Color(0xFFA9B2B8)
    val Accent = Color(0xFF8FD3FF)
    val OnAccent = Color(0xFF06202E)
    val Warning = Color(0xFFFFC857)

    /** Behind text that lies on the camera preview. */
    val Overlay = Color.Black.copy(alpha = 0.6f)
}

/** Off by choice is no reason to worry; missing sound is. */
internal fun soundColor(sound: Sound) =
    if (sound == Sound.Unavailable) DashCamColors.Warning else DashCamColors.Text

val PanelShape = RoundedCornerShape(12.dp)

private val colorScheme = darkColorScheme(
    primary = DashCamColors.Accent,
    onPrimary = DashCamColors.OnAccent,
    background = DashCamColors.Background,
    onBackground = DashCamColors.Text,
    surface = DashCamColors.Background,
    onSurface = DashCamColors.Text,
    onSurfaceVariant = DashCamColors.SecondaryText,
    surfaceContainer = DashCamColors.Surface,
    surfaceContainerHigh = DashCamColors.Surface,
    surfaceContainerHighest = DashCamColors.Surface,
    error = DashCamColors.Record,
    onError = DashCamColors.Text,
)

/** Always dark: the app is used in a car at night. */
@Composable
fun DashCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colorScheme, content = content)
}
