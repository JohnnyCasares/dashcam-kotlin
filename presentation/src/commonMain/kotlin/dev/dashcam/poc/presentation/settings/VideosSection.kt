package dev.dashcam.poc.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.Strings

internal fun LazyGridScope.videosSection(state: SettingsUiState, viewModel: SettingsViewModel) {
    item(span = { GridItemSpan(maxLineSpan) }) {
        SectionTitle(Strings.VIDEOS, note = Strings.APPLIES_TO_NEXT.takeIf { state.appliesToNextRecording })
    }
    item(span = { GridItemSpan(maxLineSpan) }) {
        ClipLengthCard(state.clipLength, viewModel::selectClipLength)
    }
}

@Composable
private fun ClipLengthCard(selected: ClipLength, onSelect: (ClipLength) -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .padding(16.dp),
    ) {
        Text(Strings.CLIP_LENGTH, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
        Detail(Strings.CLIP_LENGTH_TEXT)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.selectableGroup(),
        ) {
            ClipLength.entries.forEach { length ->
                Choice(Strings.clipLengthName(length), length == selected, onSelect = { onSelect(length) })
            }
        }
    }
}

@Composable
private fun Choice(text: String, isSelected: Boolean, onSelect: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (isSelected) DashCamColors.Accent else DashCamColors.Background)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 48.dp)
            .widthIn(min = 72.dp)
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text,
            color = if (isSelected) DashCamColors.OnAccent else DashCamColors.Text,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}
