package dev.dashcam.poc.presentation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.presentation.settings.Warning

@Composable
fun SectionTitle(text: String, note: String? = null) {
    Column(Modifier.padding(horizontal = 4.dp)) {
        Text(text, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
        if (note != null) {
            Warning(note)
        }
    }
}
