package dev.dashcam.poc.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.PlatformViews
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.TopBar
import dev.dashcam.poc.presentation.formatApproximateDuration
import dev.dashcam.poc.presentation.formatSize

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    platformViews: PlatformViews,
    recordingBar: @Composable () -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    platformViews.BackHandler(enabled = true, onBack)

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopBar(title = Strings.SETTINGS, onBack = onBack)
        recordingBar()
        LazyVerticalGrid(
            columns = GridCells.Adaptive(300.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                SectionTitle(
                    Strings.VIDEO_QUALITY,
                    note = Strings.APPLIES_TO_NEXT.takeIf { state.appliesToNextRecording },
                )
            }
            items(state.qualities, key = { it.quality }) { option ->
                QualityCard(option, onSelect = { viewModel.selectQuality(option.quality) })
            }
            if (state.notificationsOff) {
                item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.NOTIFICATION_SECTION) }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    NotificationCard(onTurnOn = viewModel::turnOnNotifications)
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, note: String? = null) {
    Column(Modifier.padding(horizontal = 4.dp)) {
        Text(text, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
        if (note != null) {
            Text(note, color = DashCamColors.Warning, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun QualityCard(option: QualityOption, onSelect: () -> Unit) {
    val borderColor = if (option.isSelected) DashCamColors.Accent else Color.Transparent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .alpha(if (option.isSupported) 1f else 0.5f)
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .border(2.dp, borderColor, PanelShape)
            .selectable(
                selected = option.isSelected,
                enabled = option.isSupported,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(16.dp),
    ) {
        RadioButton(selected = option.isSelected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(
                Strings.qualityName(option.quality),
                color = DashCamColors.Text,
                style = MaterialTheme.typography.titleMedium,
            )
            Detail(Strings.qualityDescription(option.quality))
            if (option.isSupported) {
                Detail(Strings.sizePerHour(formatSize(option.quality.bytesPerHour)))
                option.roomMs?.let { Detail(Strings.roomFor(formatApproximateDuration(it))) }
            } else {
                Detail(Strings.QUALITY_UNAVAILABLE)
            }
        }
    }
}

@Composable
private fun NotificationCard(onTurnOn: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .padding(16.dp),
    ) {
        Text(
            Strings.NOTIFICATION_TEXT,
            color = DashCamColors.Text,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        PrimaryButton(Strings.TURN_ON, onTurnOn)
    }
}

@Composable
private fun Detail(text: String) {
    Text(text, color = DashCamColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
}
