package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.Strings

@Composable
internal fun TopBar(title: String, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
    ) {
        TextButton(onBack, Modifier.heightIn(min = 48.dp)) {
            Text(Strings.BACK, style = MaterialTheme.typography.titleMedium)
        }
        Text(
            title,
            color = DashCamColors.Text,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        trailing()
    }
}
