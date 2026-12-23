package dev.dashcam.poc.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** A short message; a tap dismisses it or acts on it. */
@Composable
fun MessageBar(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = DashCamColors.Overlay,
    color: Color = DashCamColors.Text,
) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .widthIn(max = 480.dp)
            .heightIn(min = 48.dp)
            .clip(PanelShape)
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text, color = color, style = MaterialTheme.typography.bodyLarge)
    }
}
